package dev.voicewarden.plugin.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.core.config.ConfigFiles;
import dev.voicewarden.core.config.ConfigLoader;
import dev.voicewarden.core.config.EngineConfig;
import dev.voicewarden.core.config.VoiceWardenConfig;
import dev.voicewarden.core.ipc.EngineProcessSupervisor;
import dev.voicewarden.core.ipc.IpcEndpoint;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigBridgesTest {

    private static final Path DATA = Path.of("/srv/mc/plugins/VoiceWarden");

    private static VoiceWardenConfig config(String... replacements) {
        String yaml = ConfigFiles.defaultConfigTemplate();
        for (int i = 0; i < replacements.length; i += 2) {
            yaml = yaml.replace(replacements[i], replacements[i + 1]);
        }
        return ConfigLoader.loadConfig(yaml).value();
    }

    @Test
    void engineFlagsAndRestartDetectionFollowConfig() {
        VoiceWardenConfig defaults = config("profile: ENGLISH_ACCURATE", "profile: ENGLISH");
        VoiceWardenConfig offline = config("profile: ENGLISH_ACCURATE", "profile: ENGLISH",
                "auto_download: true", "auto_download: false",
                "    enabled: true\n    # Hits the verifier", "    enabled: false\n    # Hits the verifier");
        assertTrue(ConfigBridges.engineArgs(offline.engine(), null).containsAll(
                List.of(ConfigBridges.ARG_NO_AUTO_DOWNLOAD, ConfigBridges.ARG_NO_DOUBLE_CHECK)));
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, offline));

        VoiceWardenConfig confirmationOnly = config("profile: ENGLISH_ACCURATE", "profile: ENGLISH",
                "require_confirmation: true", "require_confirmation: false");
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, confirmationOnly));

        VoiceWardenConfig accurate = config();
        VoiceWardenConfig accurateOff = config("    enabled: true\n    # Hits the verifier",
                "    enabled: false\n    # Hits the verifier");
        assertEquals(EngineConfig.Profile.ENGLISH_ACCURATE, accurate.engine().profile());
        assertFalse(accurate.engine().doubleCheckActive());
        assertFalse(ConfigBridges.engineRestartNeeded(accurate, accurateOff));
        assertFalse(ConfigBridges.effectiveAudioConfig(accurate).liveDetection(),
                "offline ENGLISH_ACCURATE must disable live chunk emission");
        assertTrue(ConfigBridges.effectiveAudioConfig(defaults).liveDetection(),
                "streaming ENGLISH must keep live chunk emission");

        VoiceWardenConfig accurateOptIn = config("accurate_profile: false", "accurate_profile: true");
        assertTrue(accurateOptIn.engine().doubleCheckActive());
        assertEquals(FlagSeverity.MODERATE, accurateOptIn.engine().effectiveDoubleCheckMinSeverity());
        assertEquals(FlagSeverity.MILD, defaults.engine().effectiveDoubleCheckMinSeverity());
        assertTrue(ConfigBridges.engineArgs(accurateOptIn.engine(), null).contains(ConfigBridges.ARG_DOUBLE_CHECK));
        assertTrue(ConfigBridges.engineRestartNeeded(accurate, accurateOptIn));
    }

    @Test
    void engineRestartNeededTriggersForMissingOrTerminalSupervisorStates() {
        VoiceWardenConfig defaults = config();
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, defaults, null));
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.FAILED));
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.CLOSED));
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.NEW));
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.STARTING));
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.LOADING_MODELS));
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.RUNNING));
        assertFalse(ConfigBridges.engineRestartNeeded(defaults, defaults, EngineProcessSupervisor.State.BACKOFF));

        VoiceWardenConfig changed = config("threads: 2", "threads: 3");
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, changed, EngineProcessSupervisor.State.RUNNING));
    }

    @Test
    void sileroVadAndAudioTaggingSettingsReachTheEngineAndRestartIt() {
        VoiceWardenConfig defaults = config();
        VoiceWardenConfig noVad = config("    # Skip recognition for audio the detector hears no speech in.\n    enabled: true",
                "    # Skip recognition for audio the detector hears no speech in.\n    enabled: false");
        assertEquals(List.of(ConfigBridges.ARG_NO_SILERO_VAD), ConfigBridges.engineArgs(noVad.engine(), null));
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, noVad));

        VoiceWardenConfig tuned = config("threshold: 0.5", "threshold: 0.35", "min_speech_duration_ms: 150",
                "min_speech_duration_ms: 96");
        assertEquals(List.of(ConfigBridges.ARG_VAD_THRESHOLD, "0.35", ConfigBridges.ARG_VAD_MIN_SPEECH_MS, "96",
                ConfigBridges.ARG_VAD_MIN_SILENCE_MS, "300"), ConfigBridges.engineArgs(tuned.engine(), null));
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, tuned));

        List<String> command = ConfigBridges.engineProcess(defaults, DATA, DATA.resolve("engine.jar"),
                IpcEndpoint.Tcp.ephemeral()).command(Optional.empty());
        assertTrue(command.containsAll(List.of(ConfigBridges.ARG_VAD_THRESHOLD, "0.5")), String.join(" ", command));
        assertTrue(command.containsAll(List.of(ConfigBridges.ARG_AUDIO_TAGGING_MODEL, "TINY")), String.join(" ", command));

        VoiceWardenConfig mini = config("model: TINY", "model: MINI");
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, mini));
        assertTrue(ConfigBridges.engineArgs(mini.engine(), mini.audio().musicSpam())
                .containsAll(List.of(ConfigBridges.ARG_AUDIO_TAGGING_MODEL, "MINI")));

        VoiceWardenConfig taggingOff = config(
                "  music_spam:\n    enabled: true", "  music_spam:\n    enabled: false",
                "    sound_effects:\n      enabled: true", "    sound_effects:\n      enabled: false");
        assertTrue(ConfigBridges.engineRestartNeeded(defaults, taggingOff));
        assertTrue(ConfigBridges.engineArgs(taggingOff.engine(), taggingOff.audio().musicSpam())
                .contains(ConfigBridges.ARG_NO_AUDIO_TAGGING));
    }

    @Test
    void longDataFoldersFallBackToAShortStableSocketPath() {
        Path deep = Path.of("/" + "very-long-directory-name/".repeat(6) + "plugins/VoiceWarden");
        IpcEndpoint endpoint = ConfigBridges.engineEndpoint(deep, false, Path.of("/tmp"));
        IpcEndpoint.Unix unix = assertInstanceOf(IpcEndpoint.Unix.class, endpoint);
        assertEquals(Path.of("/tmp", "vw-" + ConfigBridges.shortStableHash(deep) + ".sock"), unix.socketPath());
        assertEquals(ConfigBridges.shortStableHash(deep), ConfigBridges.shortStableHash(Path.of(deep.toString())));
        assertEquals(ConfigBridges.SOCKET_HASH_CHARS, ConfigBridges.shortStableHash(deep).length());
    }

    @Test
    void extractorWritesOnceAndReplacesChangedBinaries(@TempDir Path dir) throws IOException {
        Path target = EngineBinaryExtractor.target(dir);
        byte[] first = "engine-v1".getBytes(StandardCharsets.UTF_8);
        assertEquals(EngineBinaryExtractor.Result.EXTRACTED, EngineBinaryExtractor.extract(() -> new ByteArrayInputStream(first), target));
        assertEquals(EngineBinaryExtractor.Result.UNCHANGED, EngineBinaryExtractor.extract(() -> new ByteArrayInputStream(first), target));
        byte[] second = "engine-v2".getBytes(StandardCharsets.UTF_8);
        assertEquals(EngineBinaryExtractor.Result.EXTRACTED, EngineBinaryExtractor.extract(() -> new ByteArrayInputStream(second), target));
        assertEquals("engine-v2", Files.readString(target));
        assertEquals(EngineBinaryExtractor.Result.MISSING_RESOURCE, EngineBinaryExtractor.extract(() -> null, target));
        try (var files = Files.list(target.getParent())) {
            assertEquals(List.of(target), files.toList());
        }
    }
}
