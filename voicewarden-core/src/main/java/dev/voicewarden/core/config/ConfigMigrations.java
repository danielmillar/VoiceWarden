package dev.voicewarden.core.config;

import dev.voicewarden.core.moderation.DurationParser;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

public final class ConfigMigrations {

    private static final Set<String> LEGACY_MIC_SPAM_ACTIONS = Set.of("report", "warn", "mute");
    private static final Duration LEGACY_AUDIO_MUTE_DEFAULT = Duration.ofMinutes(5);

    private record Step(int fromVersion, int toVersion, Consumer<MigrationContext> runner) implements ConfigMigration {
        @Override
        public void migrate(MigrationContext context) {
            runner.accept(context);
        }
    }

    private record AudioMuteMigration(String path, String categoryKey) {
    }

    private static final List<AudioMuteMigration> AUDIO_MUTE_MIGRATIONS = List.of(
            new AudioMuteMigration("audio.mic_spam.mute_duration", "mic_spam"),
            new AudioMuteMigration("audio.soundboard_spam.mute_duration", "soundboard_spam"),
            new AudioMuteMigration("audio.music_spam.mute_duration", "music_spam"),
            new AudioMuteMigration("audio.music_spam.sound_effects.mute_duration", "sound_effects"));

    private static final List<ConfigMigration> CONFIG = List.of(
            new Step(2, 3, ConfigMigrations::migrateMicSpamAction),
            new Step(3, 4, ConfigMigrations::migrateAudioMuteDurations));

    private ConfigMigrations() {
    }

    public static List<ConfigMigration> config() {
        return CONFIG;
    }

    public static List<ConfigMigration> messages() {
        return List.of();
    }

    private static void migrateMicSpamAction(MigrationContext context) {
        String actionPath = "audio.mic_spam.action";
        String escalationPath = "audio.mic_spam.escalation";
        if (!context.has(actionPath)) {
            return;
        }
        Optional<String> rawAction = context.stringValue(actionPath).map(v -> v.toLowerCase(Locale.ROOT));
        if (!context.has(escalationPath) && rawAction.isPresent() && LEGACY_MIC_SPAM_ACTIONS.contains(rawAction.get())) {
            context.set(escalationPath, "[" + rawAction.get() + "]");
            context.remove(actionPath);
            context.note("migrated " + actionPath + " to " + escalationPath + ": [" + rawAction.get() + "]");
        } else {
            context.remove(actionPath);
            context.note("removed deprecated " + actionPath);
        }
    }

    private static void migrateAudioMuteDurations(MigrationContext context) {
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
                String quoted = "\"" + raw.get().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
                boolean inserted = context.insertBlock("mute_ladder.overrides", target.categoryKey(), List.of(
                        target.categoryKey() + ":",
                        "  enabled: true",
                        "  tiers:",
                        "    1: " + quoted,
                        "  max_tier_duration: \"permanent\""));
                if (!inserted) {
                    context.fail("cannot migrate custom " + target.path() + " (" + raw.get()
                            + ") into " + overridePath + "; convert mute_ladder.overrides to block YAML");
                    return;
                }
                context.remove(target.path());
                context.note("moved custom " + target.path() + " (" + raw.get() + ") to " + overridePath);
            } else {
                context.remove(target.path());
                context.note("switched " + target.categoryKey() + " to mute_ladder (removed " + target.path() + ")");
            }
        }
    }
}
