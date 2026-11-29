package dev.voicewarden.core.config;

import dev.voicewarden.core.moderation.DurationParser;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

public final class ConfigMigrations {

    private static final Set<String> LEGACY_MIC_SPAM_ACTIONS = Set.of("report", "warn", "mute");
    private static final Duration LEGACY_AUDIO_MUTE_DEFAULT = Duration.ofMinutes(5);

    private record AudioMuteMigration(String path, String categoryKey) {
    }

    private static final List<AudioMuteMigration> AUDIO_MUTE_MIGRATIONS = List.of(
            new AudioMuteMigration("audio.mic_spam.mute_duration", "mic_spam"),
            new AudioMuteMigration("audio.soundboard_spam.mute_duration", "soundboard_spam"),
            new AudioMuteMigration("audio.music_spam.mute_duration", "music_spam"),
            new AudioMuteMigration("audio.music_spam.sound_effects.mute_duration", "sound_effects"));

    private static final List<ConfigMigration> CONFIG = List.of(
            micSpamActionToEscalation(),
            audioMuteDurationToLadderOverrides());

    private static final List<ConfigMigration> MESSAGES = List.of();

    private ConfigMigrations() {
    }

    public static List<ConfigMigration> config() {
        return CONFIG;
    }

    public static List<ConfigMigration> messages() {
        return MESSAGES;
    }

    private static ConfigMigration micSpamActionToEscalation() {
        return new ConfigMigration() {
            @Override
            public int fromVersion() {
                return 2;
            }

            @Override
            public int toVersion() {
                return 3;
            }

            @Override
            public void migrate(MigrationContext context) {
                String actionPath = "audio.mic_spam.action";
                String escalationPath = "audio.mic_spam.escalation";
                if (!context.has(actionPath)) {
                    return;
                }
                Optional<String> rawAction = context.stringValue(actionPath)
                        .map(value -> value.toLowerCase(Locale.ROOT));
                if (!context.has(escalationPath) && rawAction.isPresent() && LEGACY_MIC_SPAM_ACTIONS.contains(rawAction.get())) {
                    context.set(escalationPath, "[" + rawAction.get() + "]");
                    context.remove(actionPath);
                    context.note("migrated " + actionPath + " to " + escalationPath + ": [" + rawAction.get() + "]");
                } else {
                    context.remove(actionPath);
                    context.note("removed deprecated " + actionPath);
                }
            }
        };
    }

    private static ConfigMigration audioMuteDurationToLadderOverrides() {
        return new ConfigMigration() {
            @Override
            public int fromVersion() {
                return 3;
            }

            @Override
            public int toVersion() {
                return 4;
            }

            @Override
            public void migrate(MigrationContext context) {
                for (AudioMuteMigration target : AUDIO_MUTE_MIGRATIONS) {
                    if (!context.has(target.path())) {
                        continue;
                    }
                    Optional<String> raw = context.stringValue(target.path());
                    boolean customized = false;
                    if (raw.isPresent()) {
                        try {
                            Optional<Duration> parsed = DurationParser.parse(raw.get());
                            customized = parsed.isEmpty() || !parsed.get().equals(LEGACY_AUDIO_MUTE_DEFAULT);
                        } catch (IllegalArgumentException ignored) {
                            customized = false;
                        }
                    }
                    String overridePath = "mute_ladder.overrides." + target.categoryKey();
                    if (customized && !context.has(overridePath)) {
                        String quoted = quoteYamlString(raw.get());
                        context.insertBlock("mute_ladder.overrides", target.categoryKey(), List.of(
                                target.categoryKey() + ":",
                                "  tiers:",
                                "    1: " + quoted));
                        context.remove(target.path());
                        context.note("moved custom " + target.path() + " (" + raw.get() + ") to " + overridePath);
                    } else {
                        context.remove(target.path());
                        context.note("switched " + target.categoryKey() + " to mute_ladder (removed " + target.path() + ")");
                    }
                }
            }
        };
    }

    private static String quoteYamlString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
