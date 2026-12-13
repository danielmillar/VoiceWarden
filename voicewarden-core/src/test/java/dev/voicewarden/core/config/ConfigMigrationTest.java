package dev.voicewarden.core.config;

import dev.voicewarden.api.VoiceAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigMigrationTest {

    @TempDir
    Path tempDir;

    @Test
    void v2ToV3MigratesLegacyMicSpamActionPreservingCommentsAndUserValues() {
        String legacy = """
                # Custom server header
                config-version: 2
                server_id: "survival-1"
                audio:
                  # Keep my mic spam note
                  mic_spam:
                    enabled: true
                    action: mute # custom inline
                    mute_duration: "10m"
                """;

        YamlUpdateResult result = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), legacy);

        assertTrue(result.changed());
        assertTrue(result.migrated());
        assertTrue(result.skippedReason().isEmpty());
        assertTrue(result.content().contains("# Custom server header"));
        assertTrue(result.content().contains("# Keep my mic spam note"));
        assertFalse(result.content().contains("action: mute"));
        VoiceWardenConfig loaded = ConfigLoader.loadConfig(result.content()).value();
        assertEquals("survival-1", loaded.serverId());
        assertEquals(List.of(VoiceAction.MUTE), loaded.audio().micSpam().escalation());
        assertTrue(loaded.muteLadder().overrides().containsKey(dev.voicewarden.core.moderation.ViolationCategory.MIC_SPAM));
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(10)),
                loaded.muteLadder()
                        .resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.MIC_SPAM, 0));

        YamlUpdateResult secondPass = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), result.content());
        assertFalse(secondPass.changed());
        assertFalse(secondPass.migrated());
    }

    @Test
    void v3ToV4PreservesCustomAudioMuteDurationAndSwitchesDefaultsToLadder() {
        String v3 = """
                config-version: 3
                audio:
                  mic_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "5m"
                  soundboard_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "12m"
                mute_ladder:
                  enabled: true
                  tiers:
                    1: "5m"
                    2: "15m"
                """;

        YamlUpdateResult result = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), v3);

        assertTrue(result.changed());
        assertTrue(result.migrated());
        assertTrue(result.skippedReason().isEmpty());
        assertFalse(result.content().contains("mute_duration:"));

        ConfigLoadResult<VoiceWardenConfig> loaded = ConfigLoader.loadConfig(result.content());
        assertEquals(List.of(), loaded.warnings());
        assertEquals(4, loaded.value().configVersion());
        assertEquals(dev.voicewarden.core.moderation.MuteLadderSettings.Scope.CATEGORY, loaded.value().muteLadder().scope());
        assertFalse(loaded.value().muteLadder().overrides()
                .containsKey(dev.voicewarden.core.moderation.ViolationCategory.MIC_SPAM));
        assertTrue(loaded.value().muteLadder().overrides()
                .containsKey(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM));
        var ladder = loaded.value().muteLadder();
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(12)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM, 0));
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(15)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.MIC_SPAM, 1));
    }

    @Test
    void v3ToV4PreservesCustomAudioMuteDurationWhenGlobalLadderIsDisabledOrCapped() {
        String v3 = """
                config-version: 3
                audio:
                  mic_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "48h"
                  soundboard_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "12m"
                  music_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "permanent"
                    sound_effects:
                      enabled: true
                      escalation: [warn, mute]
                      mute_duration: "5m"
                mute_ladder:
                  enabled: false
                  max_tier_duration: "5m"
                  mute-duration-minutes: 60
                  tiers:
                    1: "5m"
                    2: "15m"
                """;

        YamlUpdateResult result = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), v3);

        assertTrue(result.changed());
        assertTrue(result.migrated());
        assertTrue(result.skippedReason().isEmpty());
        assertFalse(result.content().contains("mute_duration:"));

        ConfigLoadResult<VoiceWardenConfig> loaded = ConfigLoader.loadConfig(result.content());
        assertEquals(List.of(), loaded.warnings());
        var ladder = loaded.value().muteLadder();
        assertFalse(ladder.enabled());
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(12)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM, 0));
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(12)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUNDBOARD_SPAM, 4));
        assertEquals(java.util.Optional.of(java.time.Duration.ofHours(48)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.MIC_SPAM, 0));
        assertEquals(java.util.Optional.empty(),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.MUSIC_SPAM, 0));
        assertEquals(java.util.Optional.of(java.time.Duration.ofMinutes(60)),
                ladder.resolveDuration(dev.voicewarden.core.moderation.ViolationCategory.SOUND_EFFECTS, 0));

        YamlUpdateResult secondPass = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), result.content());
        assertFalse(secondPass.changed());
        assertFalse(secondPass.migrated());
    }

    @Test
    void v3ToV4SkipsWithoutDeletingCustomDurationWhenOverridesUsesFlowMapping() {
        String v3 = """
                config-version: 3
                audio:
                  soundboard_spam:
                    enabled: true
                    escalation: [warn, mute]
                    mute_duration: "12m"
                mute_ladder:
                  enabled: false
                  overrides: {severe: {enabled: true}}
                """;

        YamlUpdateResult result = CommentPreservingYamlUpdater.forConfig()
                .merge(ConfigFiles.defaultConfigTemplate(), v3);

        assertFalse(result.changed());
        assertTrue(result.skippedReason().isPresent());
        assertTrue(result.content().contains("mute_duration: \"12m\""));
        assertTrue(result.content().contains("config-version: 3"));
    }

    @Test
    void migrationCreatesOneTimeBackupOnDiskAndSkipsBackupOnSecondRun() throws Exception {
        Path configFile = ConfigFiles.configPath(tempDir);
        String legacy = """
                config-version: 2
                server_id: "my-server"
                audio:
                  mic_spam:
                    action: report
                """;
        Files.writeString(configFile, legacy, StandardCharsets.UTF_8);

        YamlUpdateResult first = ConfigFiles.updateConfig(tempDir);
        assertTrue(first.changed());
        assertTrue(first.migrated());
        assertTrue(first.backupPath().isPresent());
        Path backup = first.backupPath().get();
        assertEquals("config.yml.v2.bak", backup.getFileName().toString());
        assertEquals(legacy, Files.readString(backup, StandardCharsets.UTF_8));

        YamlUpdateResult second = ConfigFiles.updateConfig(tempDir);
        assertFalse(second.changed());
        assertFalse(second.migrated());
        assertTrue(second.backupPath().isEmpty());
    }

    @Test
    void chainedMigrationsRunInOrderAndSupportRenameMoveAndInsertBlock() {
        String template = """
                config-version: 3
                server_id: "default"
                section:
                  renamed_key: "default"
                  overrides: {}
                moved_target:
                  item: "default"
                """;
        String user = """
                config-version: 1
                # keep comment
                server_id: "keep-me" # inline
                section:
                  old_key: "custom-value"
                  overrides: {}
                old_parent:
                  item: "moved-value"
                """;

        ConfigMigration v1ToV2 = new ConfigMigration() {
            @Override
            public int fromVersion() {
                return 1;
            }

            @Override
            public int toVersion() {
                return 2;
            }

            @Override
            public void migrate(MigrationContext context) {
                context.stringValue("section.old_key").ifPresent(val -> context.set("section.renamed_key", "\"" + val + "\""));
                context.remove("section.old_key");
                context.stringValue("old_parent.item").ifPresent(val -> context.set("moved_target.item", "\"" + val + "\""));
                context.remove("old_parent");
                context.note("migrated old_key and moved item");
            }
        };

        ConfigMigration v2ToV3 = new ConfigMigration() {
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
                String renamed = context.stringValue("section.renamed_key").orElse("");
                if (renamed.equals("custom-value")) {
                    context.insertBlock("section.overrides", "custom", List.of(
                            "custom:",
                            "  tiers:",
                            "    1: \"10m\""));
                    context.note("inserted custom override");
                }
            }
        };

        CommentPreservingYamlUpdater updater = new CommentPreservingYamlUpdater(
                "config-version", Set.of("section.overrides"), List.of(v1ToV2, v2ToV3));
        YamlUpdateResult result = updater.merge(template, user);

        assertTrue(result.changed());
        assertTrue(result.migrated());
        assertEquals(2, result.migrationNotes().size());
        assertTrue(result.content().contains("# keep comment"));
        assertTrue(result.content().contains("# inline"));

        Map<?, ?> tree = loadMap(result.content());
        assertEquals(3, tree.get("config-version"));
        assertEquals("keep-me", tree.get("server_id"));
        assertNull(tree.get("old_parent"));
        Map<?, ?> section = (Map<?, ?>) tree.get("section");
        assertEquals("custom-value", section.get("renamed_key"));
        assertNull(section.get("old_key"));
        Map<?, ?> overrides = (Map<?, ?>) section.get("overrides");
        Map<?, ?> custom = (Map<?, ?>) overrides.get("custom");
        Map<?, ?> tiers = (Map<?, ?>) custom.get("tiers");
        assertEquals("10m", tiers.get(1));
        Map<?, ?> movedTarget = (Map<?, ?>) tree.get("moved_target");
        assertEquals("moved-value", movedTarget.get("item"));
    }

    @Test
    void migrationDoesNotRunWhenUserVersionIsAlreadyUpToDateOrNewer() {
        String template = """
                config-version: 3
                flag: false
                """;
        String user = """
                config-version: 3
                flag: true
                """;
        ConfigMigration shouldNotRun = new ConfigMigration() {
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
                context.set("flag", "false");
            }
        };
        CommentPreservingYamlUpdater updater = new CommentPreservingYamlUpdater("config-version", Set.of(), List.of(shouldNotRun));
        YamlUpdateResult result = updater.merge(template, user);
        assertFalse(result.changed());
        assertFalse(result.migrated());
        assertEquals(user, result.content());
    }

    private static Map<?, ?> loadMap(String yaml) {
        return (Map<?, ?>) new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
    }
}
