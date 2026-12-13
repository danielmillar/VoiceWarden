package dev.voicewarden.plugin.pipeline;

import dev.voicewarden.core.audio.AudioConfig;
import dev.voicewarden.core.audio.MusicSpamConfig;
import dev.voicewarden.core.config.EngineConfig;
import dev.voicewarden.core.config.SileroVadConfig;
import dev.voicewarden.core.config.VoiceWardenConfig;
import dev.voicewarden.core.ipc.EngineLaunchTarget;
import dev.voicewarden.core.ipc.EngineProcessConfig;
import dev.voicewarden.core.ipc.EngineProcessSupervisor;
import dev.voicewarden.core.ipc.IpcEndpoint;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.jetbrains.annotations.Nullable;

public final class ConfigBridges {

    public static final String DATA_DIRECTORY = "data";
    public static final String ENGINE_DIRECTORY = "engine";
    public static final String ENGINE_JAR = "voicewarden-engine.jar";
    public static final String SOCKET_FILE = "engine.sock";
    public static final String ARG_NO_AUTO_DOWNLOAD = "--no-auto-download";
    public static final String ARG_DOUBLE_CHECK = "--double-check";
    public static final String ARG_NO_DOUBLE_CHECK = "--no-double-check";
    public static final String ARG_NO_SILERO_VAD = "--no-silero-vad";
    public static final String ARG_VAD_THRESHOLD = "--vad-threshold";
    public static final String ARG_VAD_MIN_SPEECH_MS = "--vad-min-speech-ms";
    public static final String ARG_VAD_MIN_SILENCE_MS = "--vad-min-silence-ms";
    public static final String ARG_NO_AUDIO_TAGGING = "--no-audio-tagging";
    public static final String ARG_AUDIO_TAGGING_MODEL = "--audio-tagging-model";
    public static final int SOCKET_HASH_CHARS = 12;

    private ConfigBridges() {
    }

    public static boolean engineRestartNeeded(
            VoiceWardenConfig previous,
            VoiceWardenConfig next,
            @Nullable EngineProcessSupervisor.State supervisorState) {
        return supervisorState == null || supervisorState.isTerminal() || engineRestartNeeded(previous, next);
    }

    public static boolean engineRestartNeeded(VoiceWardenConfig previous, VoiceWardenConfig next) {
        EngineConfig prevEngine = previous.engine();
        EngineConfig nextEngine = next.engine();
        if (prevEngine.profile() != nextEngine.profile()
                || prevEngine.threads() != nextEngine.threads()
                || prevEngine.maxMemoryMb() != nextEngine.maxMemoryMb()
                || !prevEngine.modelsDir().equals(nextEngine.modelsDir())
                || prevEngine.autoDownload() != nextEngine.autoDownload()
                || prevEngine.nicePriority() != nextEngine.nicePriority()
                || prevEngine.doubleCheckActive() != nextEngine.doubleCheckActive()
                || !prevEngine.sileroVad().equals(nextEngine.sileroVad())) {
            return true;
        }
        MusicSpamConfig prevMusic = previous.audio().musicSpam();
        MusicSpamConfig nextMusic = next.audio().musicSpam();
        return prevMusic.taggingRequired() != nextMusic.taggingRequired()
                || (nextMusic.taggingRequired() && prevMusic.model() != nextMusic.model());
    }

    public static List<String> engineArgs(EngineConfig engine, MusicSpamConfig musicSpam) {
        List<String> args = new ArrayList<>();
        if (!engine.autoDownload()) {
            args.add(ARG_NO_AUTO_DOWNLOAD);
        }
        if (engine.doubleCheckActive()) {
            if (!engine.profile().defaultDoubleCheck()) {
                args.add(ARG_DOUBLE_CHECK);
            }
        } else if (!engine.doubleCheckEnabled()) {
            args.add(ARG_NO_DOUBLE_CHECK);
        }
        SileroVadConfig vad = engine.sileroVad();
        if (!vad.enabled()) {
            args.add(ARG_NO_SILERO_VAD);
        } else {
            args.addAll(List.of(
                    ARG_VAD_THRESHOLD, BigDecimal.valueOf(vad.threshold()).stripTrailingZeros().toPlainString(),
                    ARG_VAD_MIN_SPEECH_MS, Integer.toString(vad.minSpeechDurationMs()),
                    ARG_VAD_MIN_SILENCE_MS, Integer.toString(vad.minSilenceDurationMs())));
        }
        if (musicSpam != null) {
            if (!musicSpam.taggingRequired()) {
                args.add(ARG_NO_AUDIO_TAGGING);
            } else {
                args.addAll(List.of(ARG_AUDIO_TAGGING_MODEL, musicSpam.model().name()));
            }
        }
        return List.copyOf(args);
    }

    public static AudioConfig effectiveAudioConfig(VoiceWardenConfig config) {
        Objects.requireNonNull(config, "config");
        AudioConfig audio = config.audio();
        if (!audio.liveDetection() || config.engine().profile().supportsStreaming()) {
            return audio;
        }
        return new AudioConfig(
                audio.silenceThresholdMs(),
                audio.minAudioDurationMs(),
                audio.maxUtteranceSeconds(),
                false,
                audio.liveChunkMs(),
                audio.preRollMs(),
                audio.vadRmsThreshold(),
                audio.workerThreads(),
                audio.workerQueueCapacity(),
                audio.framePoolCapacity(),
                audio.maxOpusFrameBytes(),
                audio.micSpam(),
                audio.soundboardSpam(),
                audio.musicSpam());
    }

    public static Path modelsDirectory(EngineConfig engine, Path dataFolder) {
        Path configured = Path.of(engine.modelsDir());
        return configured.isAbsolute() ? configured : dataFolder.resolve(configured);
    }

    public static EngineProcessConfig engineProcess(VoiceWardenConfig config, Path dataFolder, Path engineJar, IpcEndpoint endpoint) {
        EngineConfig engine = config.engine();
        List<String> jvmArgs = engine.maxMemoryMb() > 0
                ? List.of("--enable-native-access=ALL-UNNAMED", "-Xmx" + engine.maxMemoryMb() + "m")
                : List.of("--enable-native-access=ALL-UNNAMED");
        return new EngineProcessConfig(
                EngineProcessConfig.currentJavaExecutable(),
                new EngineLaunchTarget.Jar(engineJar),
                jvmArgs,
                endpoint,
                engine.profile().name(),
                modelsDirectory(engine, dataFolder),
                Math.max(1, engine.threads()),
                engineArgs(engine, config.audio().musicSpam()),
                dataFolder.resolve(ENGINE_DIRECTORY),
                engine.nicePriority() > 0,
                Math.clamp(engine.nicePriority(), 0, 19),
                null,
                EngineProcessConfig.Supervision.DEFAULTS);
    }

    public static IpcEndpoint engineEndpoint(Path dataFolder) {
        return engineEndpoint(dataFolder, IpcEndpoint.isWindows(), Path.of(System.getProperty("java.io.tmpdir")));
    }

    public static IpcEndpoint engineEndpoint(Path dataFolder, boolean windows, Path tempDirectory) {
        if (windows) {
            return IpcEndpoint.Tcp.ephemeral();
        }
        Path preferred = dataFolder.resolve(ENGINE_DIRECTORY).resolve(SOCKET_FILE).toAbsolutePath().normalize();
        if (preferred.toString().getBytes(StandardCharsets.UTF_8).length <= IpcEndpoint.Unix.MAX_PATH_BYTES) {
            return new IpcEndpoint.Unix(preferred);
        }
        return new IpcEndpoint.Unix(tempDirectory.resolve("vw-" + shortStableHash(dataFolder) + ".sock"));
    }

    public static String shortStableHash(Path path) {
        Objects.requireNonNull(path, "path");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(path.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, SOCKET_HASH_CHARS);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }
}
