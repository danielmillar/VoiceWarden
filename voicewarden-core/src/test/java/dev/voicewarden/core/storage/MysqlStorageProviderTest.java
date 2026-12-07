package dev.voicewarden.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MysqlStorageProviderTest {

    private static StorageConfig remote(StorageType type, String database, String jdbcParams, long timeoutMs) {
        return new StorageConfig(type, Path.of("data"), "db.internal", 3307, database, "vw", "hunter2",
                jdbcParams, 6, timeoutMs, StorageConfig.DEFAULT_RECONNECT_INTERVAL_MS, "default", true);
    }

    @Test
    void buildsMysqlAndMariadbUrls() {
        assertEquals("jdbc:mysql://db.internal:3307/voicewarden",
                MysqlStorageProvider.jdbcUrl(remote(StorageType.MYSQL, "voicewarden", "", 2000L)));
        assertEquals("jdbc:mariadb://db.internal:3307/voicewarden?useSSL=false&a=b",
                MysqlStorageProvider.jdbcUrl(remote(StorageType.MARIADB, "voicewarden", "?useSSL=false&a=b", 2000L)));
    }

    @Test
    void hikariConfigUsesShortTimeoutsAndTheRightDriver() {
        HikariConfig mysql = MysqlStorageProvider.hikariConfig(remote(StorageType.MYSQL, "voicewarden", "", 2000L));
        assertEquals("com.mysql.cj.jdbc.Driver", mysql.getDriverClassName());
        assertEquals(2000L, mysql.getConnectionTimeout());
        assertEquals(6, mysql.getMaximumPoolSize());
        assertTrue(mysql.getMaxLifetime() > mysql.getKeepaliveTime());
        assertEquals("vw", mysql.getUsername());

        HikariConfig mariadb = MysqlStorageProvider.hikariConfig(remote(StorageType.MARIADB, "voicewarden", "", 100L));
        assertEquals("org.mariadb.jdbc.Driver", mariadb.getDriverClassName());
        assertEquals(MysqlStorageProvider.MIN_HIKARI_TIMEOUT_MS, mariadb.getConnectionTimeout());
    }

    @Test
    void configDefaultsAndRedaction() {
        StorageConfig config = new StorageConfig(StorageType.MYSQL, Path.of("data"), "", 0, "vw", "", "hunter2", "",
                0, 0, -1, " ", true);
        assertEquals(StorageConfig.DEFAULT_QUERY_TIMEOUT_MS, config.queryTimeoutMs());
        assertEquals(StorageConfig.DEFAULT_RECONNECT_INTERVAL_MS, config.reconnectIntervalMs());
        assertEquals(StorageConfig.DEFAULT_SERVER_ID, config.serverId());
        assertEquals(2, config.queryTimeoutSeconds());
        assertTrue(config.networkStrikes());
        assertFalse(config.toString().contains("hunter2"));
        StorageConfig oneMs = new StorageConfig(StorageType.SQLITE, Path.of("x"), "", 0, "", "", "", "", 1, 1, 1, "s", true);
        assertEquals(1, oneMs.queryTimeoutSeconds());
    }

    @Test
    void remoteProviderNeedsADatabaseName() {
        assertThrows(IllegalArgumentException.class,
                () -> new MysqlStorageProvider(remote(StorageType.MARIADB, "", "", 2000L)));
        assertEquals(StorageType.MARIADB, StorageType.parse("mariadb"));
        assertThrows(IllegalArgumentException.class, () -> StorageType.parse("postgres"));
    }
}
