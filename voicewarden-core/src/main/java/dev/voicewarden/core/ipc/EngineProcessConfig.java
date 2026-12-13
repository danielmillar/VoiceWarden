package dev.voicewarden.core.ipc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record EngineProcessConfig(
        Path javaExecutable,
        EngineLaunchTarget launchTarget,
        List<String> jvmArgs,
        IpcEndpoint endpoint,
        String profile,
        Path modelsDir,
        int threads,
        List<String> extraEngineArgs,
        Path workingDirectory,
        boolean lowerPriority,
        int niceLevel,
        Path niceExecutable,
        Supervision supervision) {

    public record Supervision(
            Duration startupTimeout,
            Duration handshakeTimeout,
            Duration heartbeatInterval,
            int maxMissedHeartbeats,
            Duration initialBackoff,
            Duration maxBackoff,
            int maxRestartsInWindow,
            Duration restartWindow,
            Duration shutdownGrace) {

        public static final Supervision DEFAULTS = new Supervision(
                Duration.ofSeconds(60), Duration.ofSeconds(5), Duration.ofSeconds(2), 3,
                Duration.ofSeconds(1), Duration.ofSeconds(30), 5, Duration.ofMinutes(5), Duration.ofSeconds(5));

        public Supervision {
            requirePositive(startupTimeout, "startupTimeout");
            requirePositive(handshakeTimeout, "handshakeTimeout");
            requirePositive(heartbeatInterval, "heartbeatInterval");
            requirePositive(initialBackoff, "initialBackoff");
            requirePositive(maxBackoff, "maxBackoff");
            requirePositive(restartWindow, "restartWindow");
            requirePositive(shutdownGrace, "shutdownGrace");
            if (maxMissedHeartbeats < 1) {
                throw new IllegalArgumentException("maxMissedHeartbeats must be at least 1, got " + maxMissedHeartbeats);
            }
            if (maxRestartsInWindow < 1) {
                throw new IllegalArgumentException("maxRestartsInWindow must be at least 1, got " + maxRestartsInWindow);
            }
        }
    }

    public static final String ARG_PROFILE = "--profile";
    public static final String ARG_MODELS_DIR = "--models-dir";
    public static final String ARG_THREADS = "--threads";
    public static final String ARG_PARENT_PID = "--parent-pid";
    public static final String PARENT_PID_ENV_VAR = "VOICEWARDEN_PARENT_PID";

    private static final List<Path> NICE_CANDIDATES = List.of(Path.of("/usr/bin/nice"), Path.of("/bin/nice"));

    public EngineProcessConfig {
        Objects.requireNonNull(javaExecutable, "javaExecutable");
        Objects.requireNonNull(launchTarget, "launchTarget");
        jvmArgs = List.copyOf(jvmArgs);
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(modelsDir, "modelsDir");
        extraEngineArgs = List.copyOf(extraEngineArgs);
        supervision = supervision == null ? Supervision.DEFAULTS : supervision;
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1, got " + threads);
        }
        if (niceLevel < 0 || niceLevel > 19) {
            throw new IllegalArgumentException("niceLevel must be 0..19, got " + niceLevel);
        }
        if (endpoint instanceof IpcEndpoint.Tcp tcp && tcp.port() == 0) {
            throw new IllegalArgumentException("Engine TCP endpoint needs a fixed port; use IpcEndpoint.Tcp.ephemeral()");
        }
    }

    public static EngineProcessConfig defaults(EngineLaunchTarget launchTarget, IpcEndpoint endpoint) {
        return new EngineProcessConfig(
                currentJavaExecutable(), launchTarget, List.of("-Xmx1536m"), endpoint, "ENGLISH",
                Path.of("models"), Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4),
                List.of(), null, true, 10, null, Supervision.DEFAULTS);
    }

    public static Path currentJavaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", IpcEndpoint.isWindows() ? "java.exe" : "java");
    }

    public Optional<Path> resolveNice() {
        if (!lowerPriority || IpcEndpoint.isWindows()) {
            return Optional.empty();
        }
        if (niceExecutable != null) {
            return Files.isExecutable(niceExecutable) ? Optional.of(niceExecutable) : Optional.empty();
        }
        return NICE_CANDIDATES.stream().filter(Files::isExecutable).findFirst();
    }

    public List<String> command(Optional<Path> nice) {
        List<String> command = new ArrayList<>();
        nice.ifPresent(path -> command.addAll(List.of(path.toString(), "-n", Integer.toString(niceLevel))));
        command.add(javaExecutable.toString());
        command.addAll(jvmArgs);
        command.addAll(launchTarget.toJavaArgs());
        command.addAll(endpoint.toEngineArgs());
        command.addAll(List.of(
                ARG_PROFILE, profile,
                ARG_MODELS_DIR, modelsDir.toAbsolutePath().toString(),
                ARG_THREADS, Integer.toString(threads)));
        command.addAll(extraEngineArgs);
        return List.copyOf(command);
    }

    private static void requirePositive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (!duration.isPositive()) {
            throw new IllegalArgumentException(name + " must be positive, got " + duration);
        }
    }
}
