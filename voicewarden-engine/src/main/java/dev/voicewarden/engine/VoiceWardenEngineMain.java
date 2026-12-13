package dev.voicewarden.engine;

import dev.voicewarden.core.ipc.EngineProcessConfig;
import dev.voicewarden.core.ipc.IpcAuthToken;
import dev.voicewarden.core.ipc.IpcServerChannel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceWardenEngineMain {

    private static final String VERSION_RESOURCE = "engine-version.properties";
    public static final String ENGINE_VERSION = loadEngineVersion();
    public static final int EXIT_USAGE = 64;
    public static final int EXIT_IO = 74;
    public static final int EXIT_CONFIG = 78;

    private static final Logger LOG = LoggerFactory.getLogger(VoiceWardenEngineMain.class);

    private VoiceWardenEngineMain() {
    }

    private static String loadEngineVersion() {
        try (InputStream in = VoiceWardenEngineMain.class.getResourceAsStream(VERSION_RESOURCE)) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String version = props.getProperty("version", "").trim();
                if (!version.isEmpty() && !version.contains("${")) {
                    return version;
                }
            }
        } catch (IOException ignored) {
        }
        String impl = VoiceWardenEngineMain.class.getPackage().getImplementationVersion();
        return impl == null || impl.isBlank() ? "unknown" : impl.trim();
    }

    public static void main(String[] args) {
        System.exit(run(args, System.getenv()));
    }

    static int run(String[] args, Map<String, String> environment) {
        EngineOptions options;
        try {
            options = EngineOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("voicewarden-engine: " + e.getMessage());
            System.err.println(EngineOptions.USAGE);
            return EXIT_USAGE;
        }
        IpcAuthToken token;
        try {
            token = IpcAuthToken.fromEnvironment(environment);
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println("voicewarden-engine: " + e.getMessage());
            return EXIT_CONFIG;
        }
        long parentPid;
        try {
            parentPid = resolveParentPid(options, environment);
        } catch (IllegalArgumentException e) {
            System.err.println("voicewarden-engine: " + e.getMessage());
            return EXIT_CONFIG;
        }
        Optional<ProcessHandle> parentHandle = Optional.empty();
        if (parentPid > 0L) {
            parentHandle = ProcessHandle.of(parentPid);
            if (parentHandle.isEmpty() || !parentHandle.get().isAlive()) {
                LOG.info("Parent process (pid {}) is no longer alive; exiting without starting", parentPid);
                return EngineIpcServer.EXIT_OK;
            }
        }
        IpcServerChannel channel;
        try {
            channel = IpcServerChannel.bind(options.endpoint(), token, ENGINE_VERSION, options.profile().name());
        } catch (IOException e) {
            System.err.println("voicewarden-engine: could not listen on " + options.endpoint().address() + ": "
                    + e.getMessage());
            return EXIT_IO;
        }
        channel.onRejection(reason -> LOG.warn("Rejected an IPC client: {}", reason));
        BooleanSupplier parentAlive = parentHandle.<BooleanSupplier>map(handle -> handle::isAlive).orElse(() -> true);
        EngineIpcServer server = new EngineIpcServer(channel, options.profile().name(), options.workers(),
                options.maxQueuedPerLane(), EngineIpcServer.DEFAULT_IDLE_STREAM_TIMEOUT,
                parentAlive, EngineIpcServer.DEFAULT_PARENT_CHECK_INTERVAL);
        parentHandle.ifPresent(handle -> armParentWatchdog(handle, server));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "voicewarden-engine-shutdown"));
        LOG.info("VoiceWarden engine {} listening on {} (profile {}, models {})", ENGINE_VERSION,
                channel.endpoint().address(), options.profile(), options.modelsDir());
        Thread.ofPlatform().name("voicewarden-engine-loader").daemon().start(() -> load(options, server));
        int code = server.run();
        server.close();
        LOG.info("VoiceWarden engine exiting with code {}", code);
        return code;
    }

    static long resolveParentPid(EngineOptions options, Map<String, String> environment) {
        if (options.parentPid() > 0L) {
            return options.parentPid();
        }
        String raw = environment.get(EngineProcessConfig.PARENT_PID_ENV_VAR);
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        return EngineOptions.positiveLong(raw, EngineProcessConfig.PARENT_PID_ENV_VAR);
    }

    private static void armParentWatchdog(ProcessHandle parent, EngineIpcServer server) {
        long pid = parent.pid();
        parent.onExit().thenRun(() -> server.onParentExited("parent process (pid " + pid + ") exited"));
        Thread.ofPlatform().name("voicewarden-engine-stdin-watchdog").daemon().start(() -> {
            byte[] buffer = new byte[64];
            try {
                while (System.in.read(buffer) != -1) {
                    if (!parent.isAlive()) {
                        server.onParentExited("parent process (pid " + pid + ") exited");
                        return;
                    }
                }
            } catch (IOException ignored) {
                LOG.debug("Engine stdin closed while watching parent pid {}", pid);
            }
            if (!parent.isAlive()) {
                server.onParentExited("parent process (pid " + pid + ") exited (stdin closed)");
            }
        });
    }

    static void load(EngineOptions options, EngineIpcServer server) {
        SpeechRecognizerEngine engine = null;
        SpeechGate gate = SpeechGate.OPEN;
        AudioTagger tagger = AudioTagger.NONE;
        try {
            VerifiedDownloader http = VerifiedDownloader.createDefault();
            new NativeLibraryLoader(options.modelsDir(), options.autoDownload(), http, NativePlatform.current())
                    .ensureLoaded();
            ModelDownloader models = new ModelDownloader(options.modelsDir(), options.autoDownload(), http);
            EngineProfile profile = options.profile();
            Path primaryDir = models.ensure(profile.primary());
            Path verifierDir = options.doubleCheck() ? models.ensure(profile.verifier().orElseThrow()) : null;
            gate = speechGate(options.sileroVad(), models, dir -> SileroVadGate.open(dir, options.sileroVad()));
            tagger = audioTagger(options.audioTagging(), models,
                    dir -> SherpaAudioTagger.open(dir, options.audioTagging().model()));
            engine = SherpaOnnxSpeechEngine.create(profile, primaryDir, verifierDir, options.threads(),
                    new DoubleCheckEvaluator(), gate, tagger);
            server.attachEngine(engine);
        } catch (Exception | LinkageError e) {
            if (e instanceof ModelUnavailableException || e instanceof ModelLayoutException) {
                LOG.error("VoiceWarden engine could not start: {}", e.getMessage());
            } else {
                LOG.error("VoiceWarden engine could not start: {}", e.getMessage(), e);
            }
            if (engine != null) {
                engine.close();
            } else {
                gate.close();
                tagger.close();
            }
            server.failStartup(e);
        }
    }

    static SpeechGate speechGate(SileroVadSettings settings, ModelDownloader models, Function<Path, SpeechGate> opener) {
        return speechGate(settings, SileroVadGate.ARTIFACT, models, opener);
    }

    static SpeechGate speechGate(
            SileroVadSettings settings, ModelArtifact artifact, ModelDownloader models, Function<Path, SpeechGate> opener) {
        return openOptional("Silero VAD", "every utterance goes to speech recognition", settings.enabled(),
                artifact, models, opener, SpeechGate::describe, SpeechGate.OPEN);
    }

    static AudioTagger audioTagger(
            AudioTaggingSettings settings, ModelDownloader models, Function<Path, AudioTagger> opener) {
        return openOptional("Audio tagging model", "music/sound-effect tagging is off", settings.enabled(),
                settings.model().artifact(), models, opener, AudioTagger::describe, AudioTagger.NONE);
    }

    private static <T> T openOptional(
            String label, String fallbackEffect, boolean enabled, ModelArtifact artifact,
            ModelDownloader models, Function<Path, T> opener, Function<T, String> describe, T fallback) {
        if (!enabled) {
            LOG.info("{} is turned off; {}", label, fallbackEffect);
            return fallback;
        }
        Path dir;
        try {
            dir = models.ensure(artifact);
        } catch (ModelUnavailableException e) {
            LOG.warn("{} is unavailable, so {}. {}", label, fallbackEffect, e.getMessage());
            return fallback;
        } catch (IOException | RuntimeException e) {
            LOG.warn("{} could not be installed, so {}: {}", label, fallbackEffect, e.getMessage());
            return fallback;
        }
        try {
            T opened = opener.apply(dir);
            LOG.info("{} ready: {}", label, describe.apply(opened));
            return opened;
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("{} in {} could not be loaded, so {}: {}", label, dir, fallbackEffect, e.toString());
            return fallback;
        }
    }
}
