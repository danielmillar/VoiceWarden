package dev.voicewarden.core.config;

public interface ConfigMigration {

    int fromVersion();

    int toVersion();

    void migrate(MigrationContext context);
}
