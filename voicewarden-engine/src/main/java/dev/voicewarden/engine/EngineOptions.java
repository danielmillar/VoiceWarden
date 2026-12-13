package dev.voicewarden.engine;

import dev.voicewarden.core.ipc.EngineProcessConfig;
import dev.voicewarden.core.ipc.IpcEndpoint;
import java.nio.file.Path;
import java.util.Objects;

public record EngineOptions(
        IpcEndpoint endpoint,
        EngineProfile profile,
        Path modelsDir,
        int threads,
        int workers,
        int maxQueuedPerLane,
        boolean autoDownload,
        boolean doubleCheck,
        SileroVadSettings sileroVad,
        AudioTaggingSettings audioTagging,
        long parentPid) {

    public static final String ARG_NO_SILERO_VAD = "--no-silero-vad";
    public static final String ARG_VAD_MIN_SPEECH_MS = "--vad-min-speech-ms";

    public static final String USAGE = """
            Usage: voicewarden-engine (--ipc-socket <path> | --ipc-port <port>) [--profile ENGLISH|ENGLISH_ACCURATE|MULTILANG|MULTILANG_GLOBAL] [--models-dir <dir>] [--threads <n>] [--workers <n>] [--max-queued <n>] [--no-auto-download] [--double-check | --no-double-check] [--no-silero-vad] [--vad-threshold <0-1>] [--vad-min-speech-ms <ms>] [--vad-min-silence-ms <ms>] [--no-audio-tagging] [--audio-tagging-model TINY|MINI] [--parent-pid <pid>]
            The supervisor passes the IPC auth token in VOICEWARDEN_IPC_TOKEN and optionally its PID in VOICEWARDEN_PARENT_PID.""";

    public EngineOptions {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(modelsDir, "modelsDir");
        Objects.requireNonNull(sileroVad, "sileroVad");
        Objects.requireNonNull(audioTagging, "audioTagging");
        if (parentPid < 0L) {
            throw new IllegalArgumentException("parentPid must be non-negative, got " + parentPid);
        }
    }

    public EngineOptions(
            IpcEndpoint endpoint,
            EngineProfile profile,
            Path modelsDir,
            int threads,
            int workers,
            int maxQueuedPerLane,
            boolean autoDownload,
            boolean doubleCheck,
            SileroVadSettings sileroVad,
            AudioTaggingSettings audioTagging) {
        this(endpoint, profile, modelsDir, threads, workers, maxQueuedPerLane, autoDownload, doubleCheck,
                sileroVad, audioTagging, 0L);
    }

    public static int defaultThreads() {
        return Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);
    }

    public static EngineOptions parse(String[] args) {
        Objects.requireNonNull(args, "args");
        String socket = null;
        String port = null;
        EngineProfile profile = EngineProfile.DEFAULT;
        Path modelsDir = Path.of("models");
        int threads = defaultThreads();
        int workers = 2;
        int maxQueued = FairTranscriptionScheduler.DEFAULT_MAX_QUEUED_PER_PLAYER_LANE;
        boolean autoDownload = true;
        Boolean doubleCheckOverride = null;
        boolean sileroVad = true;
        float vadThreshold = SileroVadSettings.DEFAULT_THRESHOLD;
        int vadMinSpeechMs = SileroVadSettings.DEFAULT_MIN_SPEECH_MS;
        int vadMinSilenceMs = SileroVadSettings.DEFAULT_MIN_SILENCE_MS;
        boolean audioTagging = true;
        AudioTaggingSettings.Model audioTaggingModel = AudioTaggingSettings.Model.TINY;
        long parentPid = 0L;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case IpcEndpoint.ARG_SOCKET -> socket = value(args, ++i, arg);
                case IpcEndpoint.ARG_PORT -> port = value(args, ++i, arg);
                case "--profile" -> profile = EngineProfile.parse(value(args, ++i, arg));
                case "--models-dir" -> modelsDir = Path.of(value(args, ++i, arg));
                case "--threads" -> threads = positive(value(args, ++i, arg), arg);
                case "--workers" -> workers = positive(value(args, ++i, arg), arg);
                case "--max-queued" -> maxQueued = positive(value(args, ++i, arg), arg);
                case "--no-auto-download" -> autoDownload = false;
                case "--double-check" -> doubleCheckOverride = Boolean.TRUE;
                case "--no-double-check" -> doubleCheckOverride = Boolean.FALSE;
                case ARG_NO_SILERO_VAD -> sileroVad = false;
                case "--vad-threshold" -> vadThreshold = parseFloat(value(args, ++i, arg), arg);
                case ARG_VAD_MIN_SPEECH_MS -> vadMinSpeechMs = positive(value(args, ++i, arg), arg);
                case "--vad-min-silence-ms" -> vadMinSilenceMs = positive(value(args, ++i, arg), arg);
                case "--no-audio-tagging" -> audioTagging = false;
                case "--audio-tagging-model" -> audioTaggingModel = AudioTaggingSettings.Model.parse(value(args, ++i, arg));
                case EngineProcessConfig.ARG_PARENT_PID -> parentPid = positiveLong(value(args, ++i, arg), arg);
                default -> throw new IllegalArgumentException("Unknown engine argument '" + arg + "'");
            }
        }
        if (socket != null && port != null) {
            throw new IllegalArgumentException("Pass either " + IpcEndpoint.ARG_SOCKET + " or " + IpcEndpoint.ARG_PORT
                    + ", not both");
        }
        if (socket == null && port == null) {
            throw new IllegalArgumentException("Missing " + IpcEndpoint.ARG_SOCKET + " <path> or "
                    + IpcEndpoint.ARG_PORT + " <port>");
        }
        IpcEndpoint endpoint = socket != null
                ? IpcEndpoint.fromEngineArgs(new String[] {IpcEndpoint.ARG_SOCKET, socket})
                : IpcEndpoint.fromEngineArgs(new String[] {IpcEndpoint.ARG_PORT, port});
        boolean requestedDoubleCheck = doubleCheckOverride != null ? doubleCheckOverride : profile.defaultDoubleCheck();
        boolean doubleCheck = requestedDoubleCheck && profile.verifier().isPresent();
        return new EngineOptions(endpoint, profile, modelsDir.toAbsolutePath().normalize(), threads, workers, maxQueued,
                autoDownload, doubleCheck,
                new SileroVadSettings(sileroVad, vadThreshold, vadMinSpeechMs, vadMinSilenceMs),
                new AudioTaggingSettings(audioTagging, audioTaggingModel),
                parentPid);
    }

    private static String value(String[] args, int index, String flag) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return args[index];
    }

    private static float parseFloat(String value, String flag) {
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be a number between 0 and 1, got '" + value + "'", e);
        }
    }

    private static int positive(String value, String flag) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 1) {
                throw new IllegalArgumentException(flag + " must be at least 1, got " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be a whole number, got '" + value + "'", e);
        }
    }

    static long positiveLong(String value, String flag) {
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed < 1L) {
                throw new IllegalArgumentException(flag + " must be at least 1, got " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be a whole number, got '" + value + "'", e);
        }
    }
}
