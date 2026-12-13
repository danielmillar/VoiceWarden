package dev.voicewarden.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.audio.AbusePolicy;
import dev.voicewarden.core.audio.AudioConfig;
import dev.voicewarden.core.audio.MicSpamConfig;
import dev.voicewarden.core.audio.MusicSpamConfig;
import dev.voicewarden.core.audio.SoundboardSpamConfig;
import dev.voicewarden.core.moderation.EscalationStep;
import dev.voicewarden.core.moderation.MuteLadderSettings;
import dev.voicewarden.core.storage.StorageType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

class ConfigLoaderTest {

    @Test
    void bundledConfigLoadsWithoutWarnings() {
        ConfigLoadResult<VoiceWardenConfig> result = ConfigLoader.loadConfig(ConfigFiles.defaultConfigTemplate());
        assertEquals(List.of(), result.warnings());
        AudioConfig audio = result.value().audio();
        assertEquals(MicSpamConfig.defaults(), audio.micSpam());
        assertEquals(SoundboardSpamConfig.defaults(), audio.soundboardSpam());
        assertEquals(MusicSpamConfig.defaults(), audio.musicSpam());
        assertEquals(VoiceAction.WARN, audio.micSpam().actionForHit(1));
        assertEquals(VoiceAction.MUTE, audio.micSpam().actionForHit(2));
        assertEquals(VoiceAction.MUTE, audio.micSpam().actionForHit(5));
    }

    @Test
    void micSpamOverridesLoadAndOutOfRangeValuesAreClampedWithWarnings() {
        String yaml = """
                audio:
                  mic_spam:
                    enabled: off
                    clipping_sample_threshold: 40000
                    clipping_ratio: 0.3
                    rms_threshold: 20000
                    min_duration_ms: 50
                    cooldown_seconds: 30
                    escalation: [report, warn, mute]
                    window_minutes: 10
                    mute_duration: "10m"
                    notify_discord: false
                """;
        ConfigLoadResult<VoiceWardenConfig> result = ConfigLoader.loadConfig(yaml);
        MicSpamConfig micSpam = result.value().audio().micSpam();

        assertFalse(micSpam.enabled());
        assertEquals(MicSpamConfig.MAX_CLIPPING_SAMPLE_THRESHOLD, micSpam.clippingSampleThreshold());
        assertEquals(0.3, micSpam.clippingRatio());
        assertEquals(20_000.0, micSpam.rmsThreshold());
        assertEquals(MicSpamConfig.MIN_DURATION_MS, micSpam.minDurationMs());
        assertEquals(30, micSpam.cooldownSeconds());
        assertEquals(List.of(VoiceAction.REPORT, VoiceAction.WARN, VoiceAction.MUTE), micSpam.escalation());
        assertEquals(10, micSpam.escalationWindowMinutes());
        assertEquals(Duration.ofMinutes(10), micSpam.muteDuration());
        assertFalse(micSpam.notifyDiscord());
        assertEquals(2, result.warnings().size(), result.warnings().toString());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("audio.mic_spam.clipping_sample_threshold")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("audio.mic_spam.min_duration_ms")));
    }

    @Test
    void invalidMicSpamActionAndDurationFallBackToDefaults() {
        String yaml = """
                audio:
                  mic_spam:
                    action: ban
                    mute_duration: "soon"
                """;
        ConfigLoadResult<VoiceWardenConfig> result = ConfigLoader.loadConfig(yaml);
        MicSpamConfig micSpam = result.value().audio().micSpam();

        assertEquals(AbusePolicy.DEFAULT_ESCALATION, micSpam.escalation());
        assertEquals(Duration.ofMinutes(5), micSpam.muteDuration());
        assertEquals(2, result.warnings().size(), result.warnings().toString());

        ConfigLoadResult<VoiceWardenConfig> legacy = ConfigLoader.loadConfig("""
                audio:
                  mic_spam:
                    action: mute
                """);
        assertEquals(List.of(VoiceAction.MUTE), legacy.value().audio().micSpam().escalation());
        assertEquals(List.of(), legacy.warnings());
    }

    @Test
    void emptyFileFallsBackToTheBundledDefaults() {
        assertEquals(ConfigLoader.loadConfig(ConfigFiles.defaultConfigTemplate()).value(), ConfigLoader.loadConfig("").value());
        assertEquals(ConfigLoader.defaultConfig(), VoiceWardenConfig.defaults());
        assertEquals(ConfigLoader.loadMessages(ConfigFiles.defaultMessagesTemplate()).value(), ConfigLoader.loadMessages("").value());
    }

    @Test
    void invalidValuesFallBackWithWarnings() {
        ConfigLoadResult<VoiceWardenConfig> result = ConfigLoader.loadConfig("""
                voice_backend: TEAMSPEAK
                engine:
                  threads: lots
                  nice_priority: 99
                moderation:
                  flag_threshold: 0
                  escalation:
                    mild: [report, shout]
                mute_ladder:
                  tiers:
                    1: "2m"
                    two: "5m"
                    3: "soon"
                  max_tier_duration: "not-a-duration"
                storage:
                  type: postgres
                """);
        VoiceWardenConfig config = result.value();
        assertEquals(VoiceWardenConfig.VoiceBackend.AUTO, config.voiceBackend());
        assertEquals(2, config.engine().threads());
        assertEquals(19, config.engine().nicePriority());
        assertEquals(1, config.moderation().flagThreshold());
        assertEquals(List.of(EscalationStep.of(VoiceAction.REPORT)), config.moderation().escalationSteps().get(FlagSeverity.MILD));
        assertEquals(new TreeMap<>(Map.of(1, java.util.Optional.of(Duration.ofMinutes(2)))), config.muteLadder().tiers());
        assertEquals(Duration.ofHours(24), config.muteLadder().maxTierDuration());
        assertEquals(StorageType.SQLITE, config.storage().type());
        assertEquals(9, result.warnings().size(), String.join("\n", result.warnings()));
        assertTrue(result.warnings().stream().allMatch(warning -> warning.startsWith("config.yml: ")));
    }

    @Test
    void perViolationMuteLadderOverridesAndInlineEscalationStepsLoadCleanly() {
        ConfigLoadResult<VoiceWardenConfig> result = ConfigLoader.loadConfig("""
                moderation:
                  escalation:
                    moderate: [warn, "mute:10m", "cmd:kick {player} profanity"]
                    severe: ["mute:1h", "mute:permanent"]
                audio:
                  soundboard_spam:
                    escalation: [warn, "mute:5m", "mute:30m"]
                mute_ladder:
                  scope: SHARED
                  max_tier_duration: permanent
                  overrides:
                    severe:
                      tiers:
                        1: "1h"
                        2: "permanent"
                      max_tier_duration: "permanent"
                      reset_after_days: 90
                    soundboard_spam:
                      tiers:
                        1: "2m"
                        2: "10m"
                      reset_after_days: 7
                """);
        assertEquals(List.of(), result.warnings());
        VoiceWardenConfig config = result.value();
        assertEquals(dev.voicewarden.core.moderation.MuteLadderSettings.Scope.SHARED, config.muteLadder().scope());
        assertEquals(null, config.muteLadder().maxTierDuration());

        var moderateSteps = config.moderation().escalationSteps().get(FlagSeverity.MODERATE);
        assertEquals(3, moderateSteps.size());
        assertEquals(Duration.ofMinutes(10), moderateSteps.get(1).duration());
        assertTrue(moderateSteps.get(2).isCommand());
        assertEquals("kick {player} profanity", moderateSteps.get(2).command());

        var severeSteps = config.moderation().escalationSteps().get(FlagSeverity.SEVERE);
        assertTrue(severeSteps.get(1).isPermanentMute());

        var sbSteps = config.audio().soundboardSpam().escalationSteps();
        assertEquals(Duration.ofMinutes(5), sbSteps.get(1).duration());
        assertEquals(Duration.ofMinutes(30), sbSteps.get(2).duration());

        var ladder = config.muteLadder();
        assertEquals(java.util.Optional.of(Duration.ofHours(1)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SEVERE, 0));
        assertEquals(java.util.Optional.empty(),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SEVERE, 1));
        assertEquals(java.util.Optional.of(Duration.ofMinutes(2)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM, 0));
        assertEquals(java.util.Optional.of(Duration.ofMinutes(10)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM, 1));
    }

    @Test
    void conversationContextSettingsLoadAndClamp() {
        ConfigLoadResult<VoiceWardenConfig> custom = ConfigLoader.loadConfig("""
                transcripts:
                  context_lines: 0
                  context_window_seconds: 120
                  context_radius_blocks: 16
                """);
        assertEquals(new TranscriptConfig(43_200, 500, 0, 120, 16), custom.value().transcripts());
        assertFalse(custom.value().transcripts().contextEnabled());
        assertTrue(custom.warnings().isEmpty(), String.join("\n", custom.warnings()));

        ConfigLoadResult<VoiceWardenConfig> invalid = ConfigLoader.loadConfig("""
                transcripts:
                  context_lines: -3
                  context_window_seconds: 1
                  context_radius_blocks: far
                """);
        TranscriptConfig transcripts = invalid.value().transcripts();
        assertEquals(new TranscriptConfig(43_200, 500, 0, 10, 48), transcripts);
        assertEquals(3, invalid.warnings().size(), String.join("\n", invalid.warnings()));
        assertFalse(transcripts.contextEnabled());
        assertTrue(transcripts.sameRetention(new TranscriptConfig(43_200, 500, 4, 60, 1)));
        assertFalse(transcripts.sameRetention(new TranscriptConfig(60, 500, 4, 60, 48)));
    }

    @Test
    void sileroVadSettingsAreReadAndClamped() {
        VoiceWardenConfig tuned = ConfigLoader.loadConfig("""
                engine:
                  silero_vad:
                    enabled: off
                    threshold: 0.35
                    min_speech_duration_ms: 100
                    min_silence_duration_ms: 450
                """).value();
        assertEquals(new SileroVadConfig(false, 0.35, 100, 450), tuned.engine().sileroVad());

        ConfigLoadResult<VoiceWardenConfig> wild = ConfigLoader.loadConfig("""
                engine:
                  silero_vad:
                    threshold: 1.5
                    min_speech_duration_ms: 5
                    min_silence_duration_ms: 60000
                """);
        assertEquals(new SileroVadConfig(true, SileroVadConfig.MAX_THRESHOLD, SileroVadConfig.MIN_DURATION_MS,
                SileroVadConfig.MAX_SILENCE_DURATION_MS), wild.value().engine().sileroVad());
        assertEquals(3, wild.warnings().size(), String.join("\n", wild.warnings()));
        assertTrue(wild.warnings().stream().allMatch(w -> w.contains("engine.silero_vad.")), String.join("\n",
                wild.warnings()));

        ConfigLoadResult<VoiceWardenConfig> missing = ConfigLoader.loadConfig("engine:\n  threads: 3\n");
        assertEquals(ConfigLoader.defaultConfig().engine().sileroVad(), missing.value().engine().sileroVad());
        assertTrue(missing.warnings().isEmpty(), String.join("\n", missing.warnings()));
    }

    @Test
    void coercesCommonOperatorSpellings() {
        VoiceWardenConfig config = ConfigLoader.loadConfig("""
                server_id: 42
                voice_backend: plasmovoice
                wordlist:
                  languages: EN
                  mute-list: [badword]
                mutes:
                  block:
                    groups: open-only
                voice_report:
                  mode: gui
                  preset_minutes: ["2", 4]
                discord:
                  color: 255
                discord_mute:
                  color: "0x00FF00"
                commands:
                  keyword_commands:
                    griefing: "kick {player}"
                    raid: ["say {player} {words}", "ban {player}"]
                  mute_commands: "say muted {player}"
                storage:
                  password: 123456
                  port: "3307"
                """).value();
        assertEquals("42", config.serverId());
        assertEquals(VoiceWardenConfig.VoiceBackend.PLASMOVOICE, config.voiceBackend());
        assertEquals(List.of("en"), config.wordlist().enabledLanguages());
        assertEquals(List.of("badword"), config.wordlist().extraMuteWords());
        assertEquals(MutesConfig.GroupBlock.OPEN_ONLY, config.mutes().block().groups());
        assertEquals(VoiceReportConfig.Mode.GUI, config.voiceReport().mode());
        assertEquals(List.of(2, 4), config.voiceReport().presetMinutes());
        assertEquals(255, config.discord().flagWebhook().embedColor());
        assertEquals(0x00FF00, config.discord().muteWebhook().embedColor());
        assertEquals(List.of("griefing", "raid"), new ArrayList<>(config.commands().keywordCommands().keySet()));
        assertEquals(List.of("kick {player}"), config.commands().keywordCommands().get("griefing"));
        assertEquals(List.of("say muted {player}"), config.commands().muteCommands());
        assertEquals("123456", config.storage().password());
        assertEquals(3307, config.storage().port());
    }

    @Test
    void voiceReportAudioSettingsLoadClampAndDisable() {
        ConfigLoadResult<VoiceWardenConfig> tooLong = ConfigLoader.loadConfig("""
                voice_report:
                  webhook_url: "https://discord.com/api/webhooks/2/token"
                  include_audio: true
                  audio_buffer_seconds: 500
                """);
        assertEquals(120, tooLong.value().voiceReport().audioBufferSeconds());
        assertTrue(tooLong.value().voiceReport().audioCaptureEnabled());
        assertTrue(tooLong.warnings().stream().anyMatch(w -> w.contains("voice_report.audio_buffer_seconds")), tooLong.warnings().toString());

        VoiceReportConfig off = ConfigLoader.loadConfig("""
                voice_report:
                  webhook_url: "https://discord.com/api/webhooks/2/token"
                  audio_buffer_seconds: 0
                """).value().voiceReport();
        assertEquals(0, off.audioBufferSeconds());
        assertFalse(off.audioCaptureEnabled());

        VoiceReportConfig noAudio = ConfigLoader.loadConfig("""
                voice_report:
                  webhook_url: "https://discord.com/api/webhooks/2/token"
                  include_audio: off
                """).value().voiceReport();
        assertFalse(noAudio.includeAudio());
        assertEquals(45, noAudio.audioBufferSeconds());
        assertFalse(noAudio.audioCaptureEnabled());

        assertFalse(ConfigLoader.defaultConfig().voiceReport().includeAudio(), "report audio uploads must be opt-in by default");
        assertFalse(ConfigLoader.defaultConfig().voiceReport().audioCaptureEnabled(), "no webhook means nothing to attach audio to");

        VoiceReportConfig webhookOnly = ConfigLoader.loadConfig("""
                voice_report:
                  webhook_url: "https://discord.com/api/webhooks/2/token"
                """).value().voiceReport();
        assertFalse(webhookOnly.includeAudio(), "configuring a webhook URL alone must not silently enable audio uploads");
        assertFalse(webhookOnly.audioCaptureEnabled());
    }

    @Test
    void brokenYamlLoadsDefaultsWithAWarning() {
        ConfigLoadResult<VoiceWardenConfig> broken = ConfigLoader.loadConfig("engine: [unclosed\n");
        assertEquals(ConfigLoader.defaultConfig(), broken.value());
        assertEquals(1, broken.warnings().size());
        ConfigLoadResult<VoiceWardenConfig> scalar = ConfigLoader.loadConfig("just text");
        assertEquals(ConfigLoader.defaultConfig(), scalar.value());
        assertEquals(1, scalar.warnings().size());
    }

    @Test
    void secretsStayOutOfToString() {
        VoiceWardenConfig config = ConfigLoader.loadConfig("""
                storage:
                  password: hunter2
                discord:
                  webhook_url: "https://discord.com/api/webhooks/1/secret-token"
                voice_report:
                  webhook_url: "https://discord.com/api/webhooks/2/other-token"
                """).value();
        String text = config.toString();
        assertFalse(text.contains("hunter2"));
        assertFalse(text.contains("secret-token"));
        assertFalse(text.contains("other-token"));
        assertTrue(text.contains("<redacted>"));
    }

    @Test
    void everyMessageKeyHasADefaultAndEveryDefaultHasAKey() {
        Map<?, ?> tree = new Yaml(new SafeConstructor(new LoaderOptions())).load(ConfigFiles.defaultMessagesTemplate());
        Set<String> leaves = new TreeSet<>();
        collectLeaves("", tree, leaves);
        leaves.remove(CommentPreservingYamlUpdater.DEFAULT_VERSION_KEY);
        leaves.removeIf(path -> path.startsWith("theme."));
        Set<String> keys = new TreeSet<>();
        for (MessageKey key : EnumSet.allOf(MessageKey.class)) {
            keys.add(key.path());
        }
        assertEquals(leaves, keys);
        ConfigLoadResult<MessagesConfig> loaded = ConfigLoader.loadMessages(ConfigFiles.defaultMessagesTemplate());
        assertEquals(List.of(), loaded.warnings());
        assertEquals(MessagesConfig.DEFAULT_THEME, loaded.value().theme());
    }

    @Test
    void messagesFallBackPerKeyAndJoinLists() {
        ConfigLoadResult<MessagesConfig> result = ConfigLoader.loadMessages("""
                prefix: "<primary>[VW]</primary> "
                mute:
                  muted: [not, "a string"]
                  unmuted: 12
                """);
        MessagesConfig messages = result.value();
        assertEquals("<primary>[VW]</primary> ", messages.prefix());
        assertEquals("not\na string", messages.get(MessageKey.MUTE_MUTED));
        assertEquals("12", messages.get(MessageKey.MUTE_UNMUTED));
        MessagesConfig defaults = ConfigLoader.loadMessages("").value();
        assertEquals(defaults.get(MessageKey.ALERTS_FLAGGED_UNCONFIRMED), messages.get(MessageKey.ALERTS_FLAGGED_UNCONFIRMED));
        assertTrue(defaults.get(MessageKey.ALERTS_FLAGGED_UNCONFIRMED).contains("unconfirmed"));
        assertTrue(defaults.get(MessageKey.COMMANDS_HELP).contains("\n"));
        assertEquals(List.of(), result.warnings());
    }

    private static void collectLeaves(String prefix, Map<?, ?> map, Set<String> out) {
        map.forEach((key, value) -> {
            String path = prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key;
            if (value instanceof Map<?, ?> nested) {
                collectLeaves(path, nested, out);
            } else {
                out.add(path);
            }
        });
    }
}
