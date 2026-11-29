package dev.voicewarden.core.config;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.audio.AudioConfig;
import dev.voicewarden.core.audio.MicSpamConfig;
import dev.voicewarden.core.audio.MusicSpamConfig;
import dev.voicewarden.core.audio.SoundboardSpamConfig;
import dev.voicewarden.core.moderation.CustomCommandSettings;
import dev.voicewarden.core.moderation.DurationParser;
import dev.voicewarden.core.moderation.EscalationStep;
import dev.voicewarden.core.moderation.MuteLadderSettings;
import dev.voicewarden.core.moderation.ViolationCategory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

public final class ConfigLoader {

    private static final Map<?, ?> DEFAULT_CONFIG_TREE = parseBundled(ConfigFiles.defaultConfigTemplate());
    private static final Map<?, ?> DEFAULT_MESSAGES_TREE = parseBundled(ConfigFiles.defaultMessagesTemplate());
    private static final VoiceWardenConfig DEFAULT_CONFIG = loadConfig(ConfigFiles.defaultConfigTemplate()).value();

    private ConfigLoader() {
    }

    public static VoiceWardenConfig defaultConfig() {
        return DEFAULT_CONFIG;
    }

    public static ConfigLoadResult<VoiceWardenConfig> loadConfig(Path file) {
        return loadConfig(readIfExists(file));
    }

    public static ConfigLoadResult<MessagesConfig> loadMessages(Path file) {
        return loadMessages(readIfExists(file));
    }

    public static ConfigLoadResult<VoiceWardenConfig> loadConfig(String yaml) {
        List<String> warnings = new ArrayList<>();
        Map<?, ?> tree = parse(yaml, ConfigFiles.CONFIG_FILE, warnings);
        ConfigReader reader = new ConfigReader(tree, DEFAULT_CONFIG_TREE, ConfigFiles.CONFIG_FILE, warnings);
        VoiceWardenConfig config = new VoiceWardenConfig(
                reader.integer("config-version", 0, Integer.MAX_VALUE),
                reader.string("server_id").strip(),
                reader.enumValue("voice_backend", VoiceWardenConfig.VoiceBackend.class),
                reader.bool("monitor_groups"),
                engine(reader),
                audio(reader),
                wordlist(reader),
                moderation(reader),
                muteLadder(reader),
                mutes(reader),
                consent(reader),
                new TranscriptConfig(
                        reader.integer("transcripts.retention_seconds", 60, 7 * 86_400),
                        reader.integer("transcripts.max_lines_per_player", 1, 100_000),
                        reader.integer("transcripts.context_lines", 0, 20),
                        reader.integer("transcripts.context_window_seconds", 10, 600),
                        reader.integer("transcripts.context_radius_blocks", 1, 1024)),
                voiceReport(reader),
                discord(reader, "discord"),
                discord(reader, "discord_mute"),
                commands(reader),
                storage(reader),
                reader.bool("placeholder_api.enabled"),
                reader.bool("update_check.enabled"),
                reader.bool("update_check.auto_update"));
        return new ConfigLoadResult<>(config, warnings);
    }

    public static ConfigLoadResult<MessagesConfig> loadMessages(String yaml) {
        List<String> warnings = new ArrayList<>();
        Map<?, ?> tree = parse(yaml, ConfigFiles.MESSAGES_FILE, warnings);
        ConfigReader reader = new ConfigReader(tree, DEFAULT_MESSAGES_TREE, ConfigFiles.MESSAGES_FILE, warnings);
        Map<MessageKey, String> messages = new EnumMap<>(MessageKey.class);
        for (MessageKey key : MessageKey.values()) {
            messages.put(key, reader.read(key.path(), "text or a list of lines",
                    raw -> ConfigReader.asStringList(raw).map(lines -> String.join("\n", lines))));
        }
        if (tree.containsKey("prefix") && !hasNestedKey(tree, "prefixes", "prefix")) {
            ConfigReader.asString(tree.get("prefix")).ifPresent(legacy -> messages.put(MessageKey.PREFIX, legacy));
        }
        Map<String, String> theme = new LinkedHashMap<>(MessagesConfig.DEFAULT_THEME);
        reader.map("theme").forEach((name, value) -> ConfigReader.asString(value)
                .map(String::strip)
                .filter(color -> !color.isEmpty())
                .ifPresent(color -> theme.put(name.strip().toLowerCase(Locale.ROOT), color)));
        Map<String, String> prefixes = new LinkedHashMap<>();
        reader.map("prefixes").forEach((name, value) -> ConfigReader.asString(value)
                .ifPresent(snippet -> prefixes.put(name.strip().toLowerCase(Locale.ROOT), snippet)));
        prefixes.put("prefix", messages.get(MessageKey.PREFIX));
        prefixes.put("hold-up", messages.get(MessageKey.HOLD_UP));
        prefixes.put("oops", messages.get(MessageKey.OOPS));
        return new ConfigLoadResult<>(new MessagesConfig(messages, theme, prefixes), warnings);
    }

    private static boolean hasNestedKey(Map<?, ?> root, String section, String key) {
        Object nested = root.get(section);
        return nested instanceof Map<?, ?> map && map.containsKey(key);
    }

    private static EngineConfig engine(ConfigReader reader) {
        return new EngineConfig(
                reader.enumValue("engine.profile", EngineConfig.Profile.class),
                reader.integer("engine.threads", 1, 64),
                reader.integer("engine.max_memory_mb", 128, 65_536),
                reader.string("engine.models_dir"),
                reader.bool("engine.auto_download"),
                reader.integer("engine.nice_priority", 0, 19),
                reader.bool("engine.double_check.enabled"),
                reader.bool("engine.double_check.require_confirmation"),
                new SileroVadConfig(
                        reader.bool("engine.silero_vad.enabled"),
                        reader.decimal("engine.silero_vad.threshold", SileroVadConfig.MIN_THRESHOLD,
                                SileroVadConfig.MAX_THRESHOLD),
                        reader.integer("engine.silero_vad.min_speech_duration_ms", SileroVadConfig.MIN_DURATION_MS,
                                SileroVadConfig.MAX_SPEECH_DURATION_MS),
                        reader.integer("engine.silero_vad.min_silence_duration_ms", SileroVadConfig.MIN_DURATION_MS,
                                SileroVadConfig.MAX_SILENCE_DURATION_MS)));
    }

    private static AudioConfig audio(ConfigReader reader) {
        return AudioConfig.builder()
                .silenceThresholdMs(reader.integer("audio.silence_threshold_ms",
                        AudioConfig.MIN_SILENCE_THRESHOLD_MS, AudioConfig.MAX_SILENCE_THRESHOLD_MS))
                .minAudioDurationMs(reader.integer("audio.min_audio_duration_ms", 0, AudioConfig.MAX_MIN_AUDIO_DURATION_MS))
                .maxUtteranceSeconds(reader.integer("audio.max_utterance_seconds",
                        AudioConfig.MIN_UTTERANCE_SECONDS, AudioConfig.MAX_UTTERANCE_SECONDS))
                .liveDetection(reader.bool("audio.live_detection"))
                .liveChunkMs(reader.integer("audio.live_chunk_ms", AudioConfig.MIN_LIVE_CHUNK_MS, AudioConfig.MAX_LIVE_CHUNK_MS))
                .preRollMs(reader.integer("audio.pre_roll_ms", 0, AudioConfig.MAX_PRE_ROLL_MS))
                .vadRmsThreshold(reader.decimal("audio.vad_rms_threshold",
                        AudioConfig.MIN_VAD_RMS_THRESHOLD, AudioConfig.MAX_VAD_RMS_THRESHOLD))
                .workerThreads(reader.integer("audio.worker_threads", AudioConfig.MIN_WORKER_THREADS, AudioConfig.MAX_WORKER_THREADS))
                .micSpam(micSpam(reader))
                .soundboardSpam(soundboardSpam(reader))
                .musicSpam(musicSpam(reader))
                .build();
    }

    private static MicSpamConfig micSpam(ConfigReader reader) {
        List<EscalationStep> escalation = micSpamEscalation(reader);
        return MicSpamConfig.withSteps(
                reader.bool("audio.mic_spam.enabled"),
                reader.integer("audio.mic_spam.clipping_sample_threshold",
                        MicSpamConfig.MIN_CLIPPING_SAMPLE_THRESHOLD, MicSpamConfig.MAX_CLIPPING_SAMPLE_THRESHOLD),
                reader.decimal("audio.mic_spam.clipping_ratio", MicSpamConfig.MIN_CLIPPING_RATIO, MicSpamConfig.MAX_CLIPPING_RATIO),
                reader.decimal("audio.mic_spam.rms_threshold", MicSpamConfig.MIN_RMS_THRESHOLD, MicSpamConfig.MAX_RMS_THRESHOLD),
                reader.integer("audio.mic_spam.min_duration_ms", MicSpamConfig.MIN_DURATION_MS, MicSpamConfig.MAX_DURATION_MS),
                reader.integer("audio.mic_spam.cooldown_seconds", 0, MicSpamConfig.MAX_COOLDOWN_SECONDS),
                escalation,
                reader.integer("audio.mic_spam.window_minutes", MicSpamConfig.MIN_WINDOW_MINUTES, MicSpamConfig.MAX_WINDOW_MINUTES),
                optionalDuration(reader, "audio.mic_spam.mute_duration", MicSpamConfig.DEFAULT_MUTE_DURATION),
                reader.bool("audio.mic_spam.notify_discord"),
                reader.integer("audio.mic_spam.burst_min_duration_ms",
                        MicSpamConfig.MIN_BURST_DURATION_MS, MicSpamConfig.MAX_BURST_DURATION_MS),
                reader.integer("audio.mic_spam.burst_count", MicSpamConfig.MIN_BURST_COUNT, MicSpamConfig.MAX_BURST_COUNT),
                reader.integer("audio.mic_spam.burst_window_seconds",
                        MicSpamConfig.MIN_BURST_WINDOW_SECONDS, MicSpamConfig.MAX_BURST_WINDOW_SECONDS));
    }

    private static SoundboardSpamConfig soundboardSpam(ConfigReader reader) {
        return SoundboardSpamConfig.withSteps(
                reader.bool("audio.soundboard_spam.enabled"),
                reader.integer("audio.soundboard_spam.repeat_count",
                        SoundboardSpamConfig.MIN_REPEAT_COUNT, SoundboardSpamConfig.MAX_REPEAT_COUNT),
                reader.integer("audio.soundboard_spam.window_seconds",
                        SoundboardSpamConfig.MIN_WINDOW_SECONDS, SoundboardSpamConfig.MAX_WINDOW_SECONDS),
                reader.decimal("audio.soundboard_spam.similarity_threshold",
                        SoundboardSpamConfig.MIN_SIMILARITY_THRESHOLD, SoundboardSpamConfig.MAX_SIMILARITY_THRESHOLD),
                reader.integer("audio.soundboard_spam.min_clip_ms",
                        SoundboardSpamConfig.MIN_CLIP_MS, SoundboardSpamConfig.MAX_CLIP_MS),
                reader.integer("audio.soundboard_spam.cooldown_seconds", 0, SoundboardSpamConfig.MAX_COOLDOWN_SECONDS),
                reader.read("audio.soundboard_spam.escalation",
                        "a non-empty list of report, warn, mute, mute:<duration>, or cmd:<command>", ConfigLoader::nonEmptySteps),
                reader.integer("audio.soundboard_spam.window_minutes",
                        SoundboardSpamConfig.MIN_ESCALATION_WINDOW_MINUTES, SoundboardSpamConfig.MAX_ESCALATION_WINDOW_MINUTES),
                optionalDuration(reader, "audio.soundboard_spam.mute_duration", SoundboardSpamConfig.DEFAULT_MUTE_DURATION),
                reader.bool("audio.soundboard_spam.notify_discord"));
    }

    private static MusicSpamConfig musicSpam(ConfigReader reader) {
        MusicSpamConfig.SoundEffects sfx = MusicSpamConfig.SoundEffects.withSteps(
                reader.bool("audio.music_spam.sound_effects.enabled"),
                reader.decimal("audio.music_spam.sound_effects.threshold",
                        MusicSpamConfig.SoundEffects.MIN_THRESHOLD, MusicSpamConfig.SoundEffects.MAX_THRESHOLD),
                reader.integer("audio.music_spam.sound_effects.repeat_count",
                        MusicSpamConfig.SoundEffects.MIN_REPEAT_COUNT, MusicSpamConfig.SoundEffects.MAX_REPEAT_COUNT),
                reader.integer("audio.music_spam.sound_effects.window_seconds",
                        MusicSpamConfig.SoundEffects.MIN_WINDOW_SECONDS, MusicSpamConfig.SoundEffects.MAX_WINDOW_SECONDS),
                reader.integer("audio.music_spam.sound_effects.cooldown_seconds",
                        0, MusicSpamConfig.SoundEffects.MAX_COOLDOWN_SECONDS),
                reader.read("audio.music_spam.sound_effects.escalation",
                        "a non-empty list of report, warn, mute, mute:<duration>, or cmd:<command>", ConfigLoader::nonEmptySteps),
                reader.integer("audio.music_spam.sound_effects.window_minutes",
                        MusicSpamConfig.SoundEffects.MIN_ESCALATION_WINDOW_MINUTES,
                        MusicSpamConfig.SoundEffects.MAX_ESCALATION_WINDOW_MINUTES),
                optionalDuration(reader, "audio.music_spam.sound_effects.mute_duration",
                        MusicSpamConfig.SoundEffects.DEFAULT_MUTE_DURATION),
                reader.bool("audio.music_spam.sound_effects.notify_discord"),
                reader.stringList("audio.music_spam.sound_effects.tags"));
        return MusicSpamConfig.withSteps(
                reader.bool("audio.music_spam.enabled"),
                reader.enumValue("audio.music_spam.model", MusicSpamConfig.TaggingModel.class),
                reader.decimal("audio.music_spam.threshold", MusicSpamConfig.MIN_THRESHOLD, MusicSpamConfig.MAX_THRESHOLD),
                reader.integer("audio.music_spam.min_duration_seconds",
                        MusicSpamConfig.MIN_DURATION_SECONDS, MusicSpamConfig.MAX_DURATION_SECONDS),
                reader.integer("audio.music_spam.detection_window_seconds",
                        MusicSpamConfig.MIN_DETECTION_WINDOW_SECONDS, MusicSpamConfig.MAX_DETECTION_WINDOW_SECONDS),
                reader.integer("audio.music_spam.cooldown_seconds", 0, MusicSpamConfig.MAX_COOLDOWN_SECONDS),
                reader.read("audio.music_spam.escalation",
                        "a non-empty list of report, warn, mute, mute:<duration>, or cmd:<command>", ConfigLoader::nonEmptySteps),
                reader.integer("audio.music_spam.window_minutes",
                        MusicSpamConfig.MIN_ESCALATION_WINDOW_MINUTES, MusicSpamConfig.MAX_ESCALATION_WINDOW_MINUTES),
                optionalDuration(reader, "audio.music_spam.mute_duration", MusicSpamConfig.DEFAULT_MUTE_DURATION),
                reader.bool("audio.music_spam.notify_discord"),
                sfx);
    }

    private static Duration optionalDuration(ConfigReader reader, String path, Duration fallback) {
        if (!reader.hasUserValue(path)) {
            return fallback;
        }
        return reader.readIfPresent(path, "a duration such as 5m", raw -> ConfigReader.asString(raw).flatMap(ConfigReader::parseDuration))
                .orElse(fallback);
    }

    private static List<EscalationStep> micSpamEscalation(ConfigReader reader) {
        if (!reader.hasUserValue("audio.mic_spam.escalation") && reader.hasUserValue("audio.mic_spam.action")) {
            return reader.readIfPresent("audio.mic_spam.action", "report, warn or mute", ConfigLoader::nonEmptySteps)
                    .orElse(EscalationStep.fromActions(MicSpamConfig.DEFAULT_ESCALATION));
        }
        return reader.read("audio.mic_spam.escalation",
                "a non-empty list of report, warn, mute, mute:<duration>, or cmd:<command>", ConfigLoader::nonEmptySteps);
    }

    private static Optional<List<EscalationStep>> nonEmptySteps(Object raw) {
        return steps(raw).filter(list -> !list.isEmpty());
    }

    private static WordlistConfig wordlist(ConfigReader reader) {
        return new WordlistConfig(
                reader.stringList("wordlist.languages").stream().map(language -> language.strip().toLowerCase(Locale.ROOT)).toList(),
                reader.bool("wordlist.partial_match"),
                reader.bool("wordlist.case_sensitive"),
                reader.stringList("wordlist.profanity_words"),
                reader.stringList("wordlist.mute-list"),
                reader.stringList("wordlist.allow_words"));
    }

    private static ModerationConfig moderation(ConfigReader reader) {
        Map<FlagSeverity, List<EscalationStep>> escalation = new EnumMap<>(FlagSeverity.class);
        for (FlagSeverity severity : FlagSeverity.values()) {
            String path = "moderation.escalation." + severity.name().toLowerCase(Locale.ROOT);
            escalation.put(severity, reader.read(path,
                    "a list of report, warn, mute, mute:<duration>, or cmd:<command>", ConfigLoader::steps));
        }
        return ModerationConfig.withSteps(
                reader.integer("moderation.flag_threshold", 1, 1_000),
                reader.integer("moderation.window_minutes", 1, 10_080),
                reader.bool("moderation.network_strikes"),
                escalation,
                reader.string("moderation.appeal_url").strip(),
                reader.bool("moderation.auto_warn_builtin"),
                reader.bool("moderation.auto_mute_builtin"));
    }

    private static Optional<List<EscalationStep>> steps(Object raw) {
        Optional<List<String>> names = ConfigReader.asStringList(raw);
        if (names.isEmpty()) {
            return Optional.empty();
        }
        List<EscalationStep> parsed = new ArrayList<>();
        for (String name : names.get()) {
            try {
                parsed.add(EscalationStep.parse(name));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
        return Optional.of(List.copyOf(parsed));
    }

    private static MuteLadderSettings muteLadder(ConfigReader reader) {
        TreeMap<Integer, Optional<Duration>> tiers = parseLadderTiers(reader, "mute_ladder.tiers", reader.map("mute_ladder.tiers"));
        Optional<Duration> maxTier = parseOptionalDuration(reader, "mute_ladder.max_tier_duration");
        Map<ViolationCategory, MuteLadderSettings.Override> overrides = parseLadderOverrides(reader);
        return new MuteLadderSettings(
                reader.bool("mute_ladder.enabled"),
                reader.enumValue("mute_ladder.scope", MuteLadderSettings.Scope.class),
                tiers,
                maxTier.orElse(null),
                Duration.ofDays(reader.integer("mute_ladder.reset_after_days", 1, 3_650)),
                Duration.ofMinutes(reader.integer("mute_ladder.mute-duration-minutes", 1, 525_600)),
                overrides);
    }

    private static TreeMap<Integer, Optional<Duration>> parseLadderTiers(
            ConfigReader reader, String path, Map<?, ?> rawMap) {
        TreeMap<Integer, Optional<Duration>> tiers = new TreeMap<>();
        rawMap.forEach((key, value) -> {
            Optional<Long> tier = ConfigReader.asLong(key);
            Optional<Optional<Duration>> duration = ConfigReader.asString(value).flatMap(ConfigLoader::parseTierDuration);
            if (tier.isPresent() && tier.get() >= 1 && tier.get() <= 1_000 && duration.isPresent()) {
                tiers.put(tier.get().intValue(), duration.get());
            } else {
                reader.warn(path + "." + key, "expected a tier number from 1 and a duration such as 15m or permanent but found '"
                        + value + "'; skipping this tier");
            }
        });
        return tiers;
    }

    private static Optional<Duration> parseOptionalDuration(ConfigReader reader, String path) {
        return reader.read(path, "a duration such as 24h or permanent",
                raw -> ConfigReader.asString(raw).flatMap(ConfigLoader::parseTierDuration));
    }

    private static Optional<Optional<Duration>> parseTierDuration(String raw) {
        try {
            return Optional.of(DurationParser.parse(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Map<ViolationCategory, MuteLadderSettings.Override> parseLadderOverrides(ConfigReader reader) {
        Map<ViolationCategory, MuteLadderSettings.Override> overrides = new EnumMap<>(ViolationCategory.class);
        reader.map("mute_ladder.overrides").forEach((rawKey, rawValue) -> {
            Optional<ViolationCategory> category = ViolationCategory.fromConfigKey(String.valueOf(rawKey));
            String entryPath = "mute_ladder.overrides." + rawKey;
            if (category.isEmpty()) {
                reader.warn(entryPath, "unknown violation category '" + rawKey + "'; skipping override");
                return;
            }
            if (!(rawValue instanceof Map<?, ?> map)) {
                reader.warn(entryPath, "expected a mapping of override settings; skipping override");
                return;
            }
            Boolean enabled = null;
            if (map.containsKey("enabled")) {
                Object val = map.get("enabled");
                if (val instanceof Boolean bool) {
                    enabled = bool;
                } else {
                    reader.warn(entryPath + ".enabled", "expected true or false");
                }
            }
            TreeMap<Integer, Optional<Duration>> tiers = null;
            if (map.containsKey("tiers")) {
                if (map.get("tiers") instanceof Map<?, ?> tierMap) {
                    tiers = parseLadderTiers(reader, entryPath + ".tiers", tierMap);
                } else {
                    reader.warn(entryPath + ".tiers", "expected a mapping of tier numbers to durations");
                }
            }
            boolean maxSet = false;
            Duration maxTier = null;
            if (map.containsKey("max_tier_duration")) {
                Optional<Optional<Duration>> parsed = ConfigReader.asString(map.get("max_tier_duration"))
                        .flatMap(ConfigLoader::parseTierDuration);
                if (parsed.isPresent()) {
                    maxSet = true;
                    maxTier = parsed.get().orElse(null);
                } else {
                    reader.warn(entryPath + ".max_tier_duration", "expected a duration such as 24h or permanent");
                }
            }
            Duration resetAfter = null;
            if (map.containsKey("reset_after_days")) {
                Optional<Long> days = ConfigReader.asLong(map.get("reset_after_days"));
                if (days.isPresent() && days.get() >= 1 && days.get() <= 3_650) {
                    resetAfter = Duration.ofDays(days.get());
                } else {
                    reader.warn(entryPath + ".reset_after_days", "expected a whole number from 1 to 3650");
                }
            }
            Duration fallback = null;
            if (map.containsKey("mute-duration-minutes")) {
                Optional<Long> mins = ConfigReader.asLong(map.get("mute-duration-minutes"));
                if (mins.isPresent() && mins.get() >= 1 && mins.get() <= 525_600) {
                    fallback = Duration.ofMinutes(mins.get());
                } else {
                    reader.warn(entryPath + ".mute-duration-minutes", "expected a whole number from 1 to 525600");
                }
            }
            overrides.put(category.get(), new MuteLadderSettings.Override(
                    enabled, tiers, maxSet, maxTier, resetAfter, fallback));
        });
        return overrides;
    }

    private static MutesConfig mutes(ConfigReader reader) {
        return new MutesConfig(
                reader.enumValue("mutes.enforcement", MutesConfig.Enforcement.class),
                reader.bool("mutes.mirror_luckperms"),
                new MutesConfig.Block(
                        reader.bool("mutes.block.proximity"),
                        reader.bool("mutes.block.whisper"),
                        reader.enumValue("mutes.block.groups", MutesConfig.GroupBlock.class),
                        reader.stringList("mutes.block.allowed_groups"),
                        reader.bool("mutes.block.listen")),
                reader.enumValue("mutes.indicator", MutesConfig.Indicator.class),
                reader.bool("mutes.notify_on_attempt"),
                reader.integer("mutes.attempt_cooldown_seconds", 0, 3_600));
    }

    private static ConsentConfig consent(ConfigReader reader) {
        return new ConsentConfig(
                reader.bool("consent.enabled"),
                reader.enumValue("consent.mode", ConsentConfig.Mode.class),
                reader.enumValue("consent.on_deny", ConsentConfig.OnDeny.class),
                reader.integer("consent.rules_version", 1, Integer.MAX_VALUE),
                reader.integer("consent.gui_delay_ticks", 0, 1_200));
    }

    private static VoiceReportConfig voiceReport(ConfigReader reader) {
        return new VoiceReportConfig(
                reader.bool("voice_report.enabled"),
                reader.enumValue("voice_report.mode", VoiceReportConfig.Mode.class),
                reader.integer("voice_report.default_minutes", 1, 720),
                reader.integer("voice_report.min_minutes", 1, 720),
                reader.integer("voice_report.max_minutes", 1, 720),
                reader.intList("voice_report.preset_minutes"),
                reader.integer("voice_report.cooldown_seconds", 0, 86_400),
                reader.integer("voice_report.max_concurrent_reports", 1, 100),
                reader.bool("voice_report.staff_chat_full_transcript"),
                reader.string("voice_report.webhook_url").strip(),
                reader.bool("voice_report.include_audio"),
                reader.integer("voice_report.audio_buffer_seconds", 0, VoiceReportConfig.MAX_AUDIO_BUFFER_SECONDS));
    }

    private static DiscordWebhookConfig discord(ConfigReader reader, String section) {
        return new DiscordWebhookConfig(
                reader.bool(section + ".enabled"),
                reader.string(section + ".webhook_url").strip(),
                reader.string(section + ".username"),
                reader.string(section + ".avatar_url").strip(),
                reader.color(section + ".color"),
                reader.string(section + ".title"),
                reader.string(section + ".footer"),
                reader.stringList(section + ".role_pings"),
                reader.enumValue(section + ".include_transcript", DiscordWebhookConfig.TranscriptInclusion.class),
                reader.bool(section + ".include_server_info"),
                reader.bool(section + ".include_audio"),
                reader.integer(section + ".timeout_seconds", 1, 120),
                reader.integer(section + ".max_retries", 0, 10),
                "discord".equals(section) && reader.bool(section + ".notify_report_only"));
    }

    private static CustomCommandSettings commands(ConfigReader reader) {
        Map<String, List<String>> keywordCommands = new LinkedHashMap<>();
        reader.map("commands.keyword_commands").forEach((keyword, value) -> {
            Optional<List<String>> commands = ConfigReader.asStringList(value);
            if (commands.isPresent()) {
                keywordCommands.put(keyword, commands.get());
            } else {
                reader.warn("commands.keyword_commands." + keyword, "expected a list of commands; skipping this keyword");
            }
        });
        return new CustomCommandSettings(
                keywordCommands,
                reader.stringList("commands.mute_commands"),
                reader.stringList("commands.profanity_commands"),
                reader.bool("commands.auto_mute_builtin.on_keyword_command"),
                reader.bool("commands.auto_mute_builtin.on_mute_command"),
                reader.bool("commands.auto_mute_builtin.on_profanity_command"));
    }

    private static StorageConfig storage(ConfigReader reader) {
        return new StorageConfig(
                reader.enumValue("storage.type", StorageConfig.Type.class),
                reader.string("storage.host").strip(),
                reader.integer("storage.port", 1, 65_535),
                reader.string("storage.database").strip(),
                reader.string("storage.username"),
                reader.string("storage.password"),
                reader.string("storage.jdbc_params").strip(),
                reader.integer("storage.max_pool_size", 1, 100),
                reader.integer("storage.query_timeout_ms", 100, 60_000));
    }

    private static String readIfExists(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
    }

    private static Map<?, ?> parse(String yaml, String fileName, List<String> warnings) {
        try {
            Object root = newYaml().load(yaml);
            if (root == null) {
                return Map.of();
            }
            if (root instanceof Map<?, ?> map) {
                return map;
            }
            warnings.add(fileName + ": the file is not a map of settings; using all defaults");
        } catch (YAMLException e) {
            warnings.add(fileName + ": could not be read as YAML (" + e.getMessage().lines().findFirst().orElse("parse error")
                    + "); using all defaults");
        }
        return Map.of();
    }

    private static Map<?, ?> parseBundled(String yaml) {
        Object root = newYaml().load(yaml);
        if (!(root instanceof Map<?, ?> map)) {
            throw new IllegalStateException("Bundled defaults are not a YAML map");
        }
        return map;
    }

    private static Yaml newYaml() {
        return new Yaml(new SafeConstructor(new LoaderOptions()));
    }
}
