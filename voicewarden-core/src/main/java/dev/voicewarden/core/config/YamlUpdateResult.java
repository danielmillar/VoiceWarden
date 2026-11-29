package dev.voicewarden.core.config;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record YamlUpdateResult(
        String content,
        boolean created,
        boolean changed,
        List<String> addedKeys,
        boolean versionUpdated,
        List<String> migrationNotes,
        Optional<Path> backupPath,
        Optional<String> skippedReason) {

    public YamlUpdateResult {
        Objects.requireNonNull(content, "content");
        addedKeys = List.copyOf(addedKeys);
        migrationNotes = List.copyOf(migrationNotes);
        Objects.requireNonNull(backupPath, "backupPath");
        Objects.requireNonNull(skippedReason, "skippedReason");
    }

    public YamlUpdateResult(
            String content,
            boolean created,
            boolean changed,
            List<String> addedKeys,
            boolean versionUpdated,
            Optional<String> skippedReason) {
        this(content, created, changed, addedKeys, versionUpdated, List.of(), Optional.empty(), skippedReason);
    }

    public boolean migrated() {
        return !migrationNotes.isEmpty();
    }

    YamlUpdateResult withBackup(Path backup) {
        return new YamlUpdateResult(content, created, changed, addedKeys, versionUpdated,
                migrationNotes, Optional.of(backup), skippedReason);
    }

    static YamlUpdateResult skipped(String content, String reason) {
        return new YamlUpdateResult(content, false, false, List.of(), false, List.of(), Optional.empty(), Optional.of(reason));
    }
}
