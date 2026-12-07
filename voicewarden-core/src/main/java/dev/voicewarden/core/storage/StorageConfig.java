package dev.voicewarden.core.storage;

import java.nio.file.Path;
import java.util.Objects;

public record StorageConfig(
        StorageType type,
        Path dataDirectory,
        String host,
        int port,
        String database,
        String username,
        String password,
        String jdbcParams,
        int maxPoolSize,
        long queryTimeoutMs,
        long reconnectIntervalMs,
        String serverId,
        boolean networkStrikes) {

    public static final String MUTE_DATABASE_FILE = "mute_history.db";
    public static final String REPORT_DATABASE_FILE = "voice_reports.db";
    public static final Path DEFAULT_DATA_DIRECTORY = Path.of("data");
    public static final int DEFAULT_PORT = 3306;
    public static final int DEFAULT_MAX_POOL_SIZE = 10;
    public static final long DEFAULT_QUERY_TIMEOUT_MS = 2000L;
    public static final long DEFAULT_RECONNECT_INTERVAL_MS = 15000L;
    public static final String DEFAULT_SERVER_ID = "default";

    public StorageConfig {
        Objects.requireNonNull(type, "type");
        dataDirectory = dataDirectory == null ? DEFAULT_DATA_DIRECTORY : dataDirectory;
        host = host == null || host.isBlank() ? "localhost" : host.trim();
        port = port <= 0 ? DEFAULT_PORT : port;
        database = database == null ? "" : database.trim();
        username = username == null ? "" : username;
        password = password == null ? "" : password;
        jdbcParams = jdbcParams == null ? "" : jdbcParams.trim();
        maxPoolSize = maxPoolSize <= 0 ? DEFAULT_MAX_POOL_SIZE : maxPoolSize;
        queryTimeoutMs = queryTimeoutMs <= 0 ? DEFAULT_QUERY_TIMEOUT_MS : queryTimeoutMs;
        reconnectIntervalMs = reconnectIntervalMs <= 0 ? DEFAULT_RECONNECT_INTERVAL_MS : reconnectIntervalMs;
        serverId = serverId == null || serverId.isBlank() ? DEFAULT_SERVER_ID : serverId.trim();
    }

    public static StorageConfig sqlite(Path dataDirectory, String serverId) {
        return new StorageConfig(
                StorageType.SQLITE, dataDirectory, "localhost", DEFAULT_PORT, "", "", "", "",
                DEFAULT_MAX_POOL_SIZE, DEFAULT_QUERY_TIMEOUT_MS, DEFAULT_RECONNECT_INTERVAL_MS, serverId, true);
    }

    public StorageConfig withDataDirectory(Path directory) {
        return new StorageConfig(type, directory, host, port, database, username, password, jdbcParams,
                maxPoolSize, queryTimeoutMs, reconnectIntervalMs, serverId, networkStrikes);
    }

    public Path muteDatabasePath() {
        return dataDirectory.resolve(MUTE_DATABASE_FILE);
    }

    public Path reportDatabasePath() {
        return dataDirectory.resolve(REPORT_DATABASE_FILE);
    }

    public int queryTimeoutSeconds() {
        return (int) Math.max(1L, (queryTimeoutMs + 999L) / 1000L);
    }

    @Override
    public String toString() {
        return "StorageConfig[type=" + type + ", dataDirectory=" + dataDirectory + ", host=" + host + ", port=" + port
                + ", database=" + database + ", username=" + username + ", password=" + (password.isEmpty() ? "" : "<redacted>")
                + ", jdbcParams=" + jdbcParams + ", maxPoolSize=" + maxPoolSize + ", queryTimeoutMs=" + queryTimeoutMs
                + ", reconnectIntervalMs=" + reconnectIntervalMs + ", serverId=" + serverId
                + ", networkStrikes=" + networkStrikes + "]";
    }
}
