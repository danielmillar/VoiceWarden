package dev.voicewarden.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.voicewarden.core.ipc.EngineClient;
import dev.voicewarden.core.ipc.EngineProcessConfig;
import dev.voicewarden.core.ipc.EngineResultListener;
import dev.voicewarden.core.ipc.IpcAuthToken;
import dev.voicewarden.core.ipc.IpcEndpoint;
import dev.voicewarden.core.ipc.IpcMessage;
import dev.voicewarden.core.ipc.IpcServerChannel;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class EngineOrphanShutdownTest {

    @Test
    void engineExitsAndRemovesUnixSocketWhenParentJvmIsForceKilled() throws Exception {
        assumeFalse(IpcEndpoint.isWindows());
        Path base = Path.of("/tmp");
        Path dir = Files.createTempDirectory(Files.isDirectory(base) ? base : Path.of(System.getProperty("java.io.tmpdir")),
                "vw-orphan");
        Path modelsDir = Files.createDirectories(dir.resolve("models"));
        Path socketPath = dir.resolve("engine.sock");
        Path readyFile = dir.resolve("engine-pid.txt");
        IpcAuthToken token = IpcAuthToken.generate();

        Path primaryLockPath = modelsDir.resolve(ModelDownloader.LOCK_DIR)
                .resolve(EngineProfile.ENGLISH_ACCURATE.primary().id() + ".lock");
        Path nativeLockPath = modelsDir.resolve(NativeLibraryLoader.NATIVE_DIR)
                .resolve(ModelDownloader.LOCK_DIR)
                .resolve(NativePlatform.current().id() + ".lock");
        Files.createDirectories(primaryLockPath.getParent());
        Files.createDirectories(nativeLockPath.getParent());

        Process parent = null;
        ProcessHandle engineHandle = null;
        try (FileChannel primaryChannel = FileChannel.open(primaryLockPath,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock primaryLock = primaryChannel.lock();
                FileChannel nativeChannel = FileChannel.open(nativeLockPath,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock nativeLock = nativeChannel.lock()) {
            assertTrue(primaryLock.isValid() && nativeLock.isValid());
            String java = EngineProcessConfig.currentJavaExecutable().toString();
            String classpath = System.getProperty("java.class.path");
            ProcessBuilder builder = new ProcessBuilder(
                    java, "-Xmx128m", "-XX:TieredStopAtLevel=1", "-cp", classpath,
                    ParentLauncherMain.class.getName(),
                    socketPath.toString(), modelsDir.toString(), readyFile.toString());
            builder.environment().put(IpcAuthToken.ENV_VAR, token.toHex());
            builder.redirectErrorStream(true);
            parent = builder.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            while (!Files.isRegularFile(readyFile)) {
                assertTrue(parent.isAlive() && System.nanoTime() < deadline,
                        "parent launcher exited before engine connected: " + readRemaining(parent));
                TimeUnit.MILLISECONDS.sleep(25);
            }
            long enginePid = Long.parseLong(Files.readString(readyFile).trim());
            engineHandle = ProcessHandle.of(enginePid).orElse(null);
            assertNotNull(engineHandle, "engine process disappeared before parent crash");
            assertTrue(engineHandle.isAlive(), "engine process must be alive before parent crash");
            assertTrue(Files.exists(socketPath), "Unix socket file must exist while engine is listening");

            parent.destroyForcibly();
            assertTrue(parent.waitFor(10, TimeUnit.SECONDS), "parent JVM did not terminate after SIGKILL");

            engineHandle.onExit().get(15, TimeUnit.SECONDS);
            assertFalse(engineHandle.isAlive(), "orphaned engine survived parent JVM crash");
            assertFalse(Files.exists(socketPath), "orphaned engine left stale Unix socket behind");

            try (IpcServerChannel rebound = IpcServerChannel.bind(
                    new IpcEndpoint.Unix(socketPath), token, VoiceWardenEngineMain.ENGINE_VERSION, "ENGLISH_ACCURATE")) {
                assertTrue(rebound.isOpen(), "fresh engine must be able to rebind the socket immediately");
            }
        } finally {
            if (parent != null && parent.isAlive()) {
                parent.destroyForcibly();
            }
            if (engineHandle != null && engineHandle.isAlive()) {
                engineHandle.destroyForcibly();
            }
            ArchiveExtractor.deleteRecursively(dir);
        }
    }

    private static String readRemaining(Process process) throws IOException {
        if (process.isAlive()) {
            return "<still running>";
        }
        return new String(process.getInputStream().readAllBytes());
    }

    public static final class ParentLauncherMain {

        private ParentLauncherMain() {
        }

        public static void main(String[] args) throws Exception {
            Path socketPath = Path.of(args[0]);
            Path modelsDir = Path.of(args[1]);
            Path readyFile = Path.of(args[2]);
            IpcAuthToken token = IpcAuthToken.fromEnvironment();
            long parentPid = ProcessHandle.current().pid();
            String java = EngineProcessConfig.currentJavaExecutable().toString();
            String classpath = System.getProperty("java.class.path");

            ProcessBuilder engineBuilder = new ProcessBuilder(List.of(
                    java, "-Xmx128m", "-XX:TieredStopAtLevel=1", "-cp", classpath,
                    VoiceWardenEngineMain.class.getName(),
                    IpcEndpoint.ARG_SOCKET, socketPath.toString(),
                    "--profile", EngineProfile.ENGLISH_ACCURATE.name(),
                    "--models-dir", modelsDir.toString(),
                    "--threads", "1",
                    "--no-auto-download",
                    "--no-silero-vad",
                    "--no-audio-tagging"));
            engineBuilder.environment().put(IpcAuthToken.ENV_VAR, token.toHex());
            engineBuilder.environment().put(EngineProcessConfig.PARENT_PID_ENV_VAR, Long.toString(parentPid));
            Process engine = engineBuilder.start();

            BlockingQueue<Long> pongs = new LinkedBlockingQueue<>();
            BlockingQueue<IpcMessage.EngineStatusResponse> statuses = new LinkedBlockingQueue<>();
            EngineResultListener listener = new EngineResultListener() {
                @Override
                public void onPong(long nonce, double roundTripMs) {
                    pongs.add(nonce);
                }

                @Override
                public void onStatus(IpcMessage.EngineStatusResponse status) {
                    statuses.add(status);
                }
            };

            EngineClient client = connectWithRetry(new IpcEndpoint.Unix(socketPath), token, engine, listener);
            assertTrue(client.ping());
            assertNotNull(pongs.poll(5, TimeUnit.SECONDS));
            assertTrue(client.requestStatus());
            IpcMessage.EngineStatusResponse status = statuses.poll(5, TimeUnit.SECONDS);
            assertNotNull(status);
            assertEquals(EngineProfile.ENGLISH_ACCURATE.name(), status.profile());
            assertFalse(status.ready());

            Path readyTmp = readyFile.resolveSibling(readyFile.getFileName() + ".tmp");
            Files.writeString(readyTmp, Long.toString(engine.pid()));
            AtomicFileOps.moveReplacing(readyTmp, readyFile);
            Thread.sleep(60_000L);
        }

        private static EngineClient connectWithRetry(
                IpcEndpoint endpoint, IpcAuthToken token, Process engine, EngineResultListener listener) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            IOException last = null;
            while (System.nanoTime() < deadline) {
                if (!engine.isAlive()) {
                    throw new IllegalStateException("Engine exited prematurely with code " + engine.exitValue());
                }
                try {
                    return EngineClient.connect(endpoint, token, Duration.ofSeconds(3), listener);
                } catch (IOException e) {
                    last = e;
                    TimeUnit.MILLISECONDS.sleep(50);
                }
            }
            throw new IOException("Engine never accepted IPC connection", last);
        }
    }
}
