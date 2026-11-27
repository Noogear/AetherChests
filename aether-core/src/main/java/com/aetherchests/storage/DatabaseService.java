package com.aetherchests.storage;

import com.aetherchests.api.chest.ChestType;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.config.MainConfig;
import com.aetherchests.config.PluginConfig;
import com.aetherchests.util.BlockPosKey;
import com.aetherchests.util.ChunkKey;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Asynchronous persistence layer supporting SQLite (WAL sequential writer) and MySQL/MariaDB (HikariCP).
 */
public final class DatabaseService {

    private final JavaPlugin plugin;
    private final PluginConfig config;

    private ExecutorService dbExecutor;
    private HikariDataSource hikariDataSource;
    private Connection sqliteConnection;
    private String tableName;
    private MainConfig.DatabaseType databaseType;

    public DatabaseService(JavaPlugin plugin, PluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void initialize() throws SQLException {
        MainConfig.DatabaseSettings db = config.database();
        this.databaseType = db.type();
        this.tableName = sanitizePrefix(db.prefix()) + "chests";

        if (databaseType == MainConfig.DatabaseType.SQLITE) {
            this.dbExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "AetherChests-SQLite");
                t.setDaemon(true);
                return t;
            });
            try {
                Class.forName("org.sqlite.JDBC");
            } catch (ClassNotFoundException ex) {
                throw new SQLException("SQLite JDBC driver not found on classpath", ex);
            }
            File dbFile = new File(plugin.getDataFolder(), "aetherchests.db");
            if (!dbFile.getParentFile().exists()) {
                dbFile.getParentFile().mkdirs();
            }
            this.sqliteConnection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
            try (Statement st = sqliteConnection.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL;");
                st.execute("PRAGMA synchronous=NORMAL;");
                st.execute("PRAGMA busy_timeout=5000;");
            }
        } else {
            this.dbExecutor = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "AetherChests-SQL");
                t.setDaemon(true);
                return t;
            });
            HikariConfig hc = new HikariConfig();
            String scheme = databaseType == MainConfig.DatabaseType.MARIADB ? "mariadb" : "mysql";
            String jdbcUrl = "jdbc:" + scheme + "://" + db.host() + ":" + db.port() + "/" + db.database()
                    + "?useSSL=" + db.useSsl()
                    + "&allowPublicKeyRetrieval=" + db.allowPublicKeyRetrieval()
                    + "&rewriteBatchedStatements=true";
            hc.setJdbcUrl(jdbcUrl);
            hc.setUsername(db.username());
            hc.setPassword(db.password());
            hc.setMaximumPoolSize(db.maxPoolSize());
            hc.setPoolName("AetherChestsPool");
            this.hikariDataSource = new HikariDataSource(hc);
        }

        createSchema();
    }

    private void createSchema() throws SQLException {
        String createSql;
        if (databaseType == MainConfig.DatabaseType.SQLITE) {
            createSql = """
                    CREATE TABLE IF NOT EXISTS %s (
                        location TEXT PRIMARY KEY,
                        world TEXT NOT NULL,
                        chunk_x INTEGER NOT NULL,
                        chunk_z INTEGER NOT NULL,
                        placer TEXT NOT NULL,
                        placer_name TEXT,
                        profile_id TEXT NOT NULL,
                        chest_type TEXT NOT NULL,
                        pages_data BLOB,
                        storage_item BLOB,
                        storage_amount TEXT,
                        storage_max_amount TEXT,
                        linked_parent TEXT,
                        linked_state INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL
                    );
                    """.formatted(tableName);
        } else {
            createSql = """
                    CREATE TABLE IF NOT EXISTS %s (
                        location VARCHAR(191) PRIMARY KEY,
                        world VARCHAR(64) NOT NULL,
                        chunk_x INT NOT NULL,
                        chunk_z INT NOT NULL,
                        placer VARCHAR(36) NOT NULL,
                        placer_name VARCHAR(32),
                        profile_id VARCHAR(64) NOT NULL,
                        chest_type VARCHAR(32) NOT NULL,
                        pages_data LONGBLOB,
                        storage_item LONGBLOB,
                        storage_amount VARCHAR(128),
                        storage_max_amount VARCHAR(128),
                        linked_parent VARCHAR(191),
                        linked_state TINYINT NOT NULL DEFAULT 0,
                        updated_at BIGINT NOT NULL,
                        INDEX idx_chunk (world, chunk_x, chunk_z)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
                    """.formatted(tableName);
        }

        try (ConnectionWrapper cw = borrowConnection(); Statement st = cw.connection().createStatement()) {
            st.execute(createSql);
            if (databaseType == MainConfig.DatabaseType.SQLITE) {
                st.execute("CREATE INDEX IF NOT EXISTS idx_" + tableName + "_chunk ON " + tableName + " (world, chunk_x, chunk_z);");
            }
            ensureAdditionalColumns(cw.connection(), st);
        }
    }

    private void ensureAdditionalColumns(Connection conn, Statement st) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        String catalog = conn.getCatalog();
        boolean hasPlacerName = hasColumn(meta, catalog, "placer_name");
        boolean hasParent = hasColumn(meta, catalog, "linked_parent");
        boolean hasState = hasColumn(meta, catalog, "linked_state");
        if (!hasPlacerName) {
            String colDef = databaseType == MainConfig.DatabaseType.SQLITE ? "TEXT" : "VARCHAR(32)";
            st.execute("ALTER TABLE " + tableName + " ADD COLUMN placer_name " + colDef + ";");
        }
        if (!hasParent) {
            String colDef = databaseType == MainConfig.DatabaseType.SQLITE ? "TEXT" : "VARCHAR(191)";
            st.execute("ALTER TABLE " + tableName + " ADD COLUMN linked_parent " + colDef + ";");
        }
        if (!hasState) {
            String colDef = databaseType == MainConfig.DatabaseType.SQLITE
                    ? "INTEGER NOT NULL DEFAULT 0"
                    : "TINYINT NOT NULL DEFAULT 0";
            st.execute("ALTER TABLE " + tableName + " ADD COLUMN linked_state " + colDef + ";");
        }
    }

    private boolean hasColumn(DatabaseMetaData meta, String catalog, String columnName) throws SQLException {
        try (ResultSet rs = meta.getColumns(catalog, null, tableName, columnName)) {
            if (rs.next()) {
                return true;
            }
        }
        try (ResultSet rs = meta.getColumns(catalog, null, tableName.toUpperCase(java.util.Locale.ROOT), columnName.toUpperCase(java.util.Locale.ROOT))) {
            return rs.next();
        }
    }

    public Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loadAllUnloaded() throws SQLException {
        Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> byChunk = new ConcurrentHashMap<>();
        List<String> invalidLocations = new ArrayList<>();

        String sql = "SELECT location, placer, placer_name, profile_id, pages_data, storage_item, storage_amount, storage_max_amount, linked_parent, linked_state FROM " + tableName;
        try (ConnectionWrapper cw = borrowConnection();
             PreparedStatement ps = cw.connection().prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String locRaw = rs.getString("location");
                BlockPosKey pos;
                try {
                    pos = BlockPosKey.deserialize(locRaw);
                } catch (Exception ex) {
                    plugin.getLogger().warning("Skipping malformed chest location in DB: " + locRaw);
                    continue;
                }

                if (config.database().deleteInvalidWorld() && Bukkit.getWorld(pos.worldName()) == null) {
                    invalidLocations.add(locRaw);
                    continue;
                }

                String profileId = rs.getString("profile_id");
                ChestProfile profile = config.profile(profileId);
                if (profile == null) {
                    plugin.getLogger().warning("Chest at " + locRaw + " references missing profile '" + profileId + "', skipping.");
                    continue;
                }

                UUID placer = UUID.fromString(rs.getString("placer"));
                String placerName = rs.getString("placer_name");
                byte[] pagesData = rs.getBytes("pages_data");
                byte[] storageItem = rs.getBytes("storage_item");
                BigInteger storageAmount = parseBigInt(rs.getString("storage_amount"), BigInteger.ZERO);
                BigInteger storageMax = parseBigInt(rs.getString("storage_max_amount"),
                        profile.chestType() == ChestType.STORAGE_UNIT ? profile.storage().maxAmount() : BigInteger.valueOf(-1));
                BlockPosKey linkedParent = parseOptionalPos(rs.getString("linked_parent"));
                LinkState linkState = LinkState.fromOrdinal(rs.getInt("linked_state"));

                UnloadedChestData data = new UnloadedChestData(
                        pos, placer, placerName, profile, pagesData, storageItem, storageAmount, storageMax, linkedParent, linkState
                );
                byChunk.computeIfAbsent(pos.toChunkKey(), k -> new ConcurrentHashMap<>()).put(pos, data);
            }
        }

        if (!invalidLocations.isEmpty()) {
            deleteBatchAsync(invalidLocations);
            plugin.getLogger().info("Queued deletion of " + invalidLocations.size() + " chests in invalid worlds.");
        }

        return byChunk;
    }

    private static BlockPosKey parseOptionalPos(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return BlockPosKey.deserialize(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    public CompletableFuture<Void> saveBatchAsync(List<ChestSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(() -> saveBatchBlocking(snapshots), dbExecutor);
    }

    public void saveBatchBlocking(List<ChestSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return;
        }
        String sql = databaseType == MainConfig.DatabaseType.SQLITE
                ? "INSERT INTO " + tableName + " (location, world, chunk_x, chunk_z, placer, placer_name, profile_id, chest_type, pages_data, storage_item, storage_amount, storage_max_amount, linked_parent, linked_state, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT(location) DO UPDATE SET "
                + "placer=excluded.placer, placer_name=excluded.placer_name, "
                + "profile_id=excluded.profile_id, chest_type=excluded.chest_type, pages_data=excluded.pages_data, "
                + "storage_item=excluded.storage_item, storage_amount=excluded.storage_amount, storage_max_amount=excluded.storage_max_amount, linked_parent=excluded.linked_parent, linked_state=excluded.linked_state, updated_at=excluded.updated_at;"
                : "INSERT INTO " + tableName + " (location, world, chunk_x, chunk_z, placer, placer_name, profile_id, chest_type, pages_data, storage_item, storage_amount, storage_max_amount, linked_parent, linked_state, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE "
                + "placer=VALUES(placer), placer_name=VALUES(placer_name), "
                + "profile_id=VALUES(profile_id), chest_type=VALUES(chest_type), pages_data=VALUES(pages_data), "
                + "storage_item=VALUES(storage_item), storage_amount=VALUES(storage_amount), storage_max_amount=VALUES(storage_max_amount), linked_parent=VALUES(linked_parent), linked_state=VALUES(linked_state), updated_at=VALUES(updated_at);";

        long now = System.currentTimeMillis();
        try (ConnectionWrapper cw = borrowConnection()) {
            Connection conn = cw.connection();
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (ChestSnapshot s : snapshots) {
                    BlockPosKey pos = s.position();
                    ChunkKey chunk = pos.toChunkKey();
                    ps.setString(1, pos.serialize());
                    ps.setString(2, pos.worldName());
                    ps.setInt(3, chunk.chunkX());
                    ps.setInt(4, chunk.chunkZ());
                    ps.setString(5, s.placerUuid());
                    ps.setString(6, s.placerName());
                    ps.setString(7, s.profileId());
                    ps.setString(8, s.chestType().name());
                    ps.setBytes(9, s.pagesData());
                    ps.setBytes(10, s.storageItemData());
                    ps.setString(11, s.storageAmount());
                    ps.setString(12, s.storageMaxAmount());
                    ps.setString(13, s.linkedParent() == null ? null : s.linkedParent().serialize());
                    ps.setInt(14, s.linkState() == null ? 0 : s.linkState().ordinal());
                    ps.setLong(15, now);
                    ps.addBatch();
                }
                ps.executeBatch();
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(prevAutoCommit);
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.SEVERE, "Failed to save batch of " + snapshots.size() + " chests", ex);
        }
    }

    public CompletableFuture<Void> deleteAsync(BlockPosKey pos) {
        return deleteBatchAsync(List.of(pos.serialize()));
    }

    public CompletableFuture<Void> deleteBatchAsync(List<String> serializedLocations) {
        if (serializedLocations.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(() -> {
            String sql = "DELETE FROM " + tableName + " WHERE location = ?";
            try (ConnectionWrapper cw = borrowConnection()) {
                Connection conn = cw.connection();
                boolean prevAutoCommit = conn.getAutoCommit();
                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (String loc : serializedLocations) {
                        ps.setString(1, loc);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    conn.commit();
                } catch (SQLException ex) {
                    conn.rollback();
                    throw ex;
                } finally {
                    conn.setAutoCommit(prevAutoCommit);
                }
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.SEVERE, "Failed to delete chest rows", ex);
            }
        }, dbExecutor);
    }

    public void close() {
        if (dbExecutor != null) {
            dbExecutor.shutdown();
            try {
                if (!dbExecutor.awaitTermination(15, TimeUnit.SECONDS)) {
                    dbExecutor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                dbExecutor.shutdownNow();
            }
        }
        if (sqliteConnection != null) {
            try {
                sqliteConnection.close();
            } catch (SQLException ignored) {
            }
        }
        if (hikariDataSource != null) {
            hikariDataSource.close();
        }
    }

    private ConnectionWrapper borrowConnection() throws SQLException {
        if (databaseType == MainConfig.DatabaseType.SQLITE) {
            return new ConnectionWrapper(sqliteConnection, false);
        }
        return new ConnectionWrapper(hikariDataSource.getConnection(), true);
    }

    private static BigInteger parseBigInt(String raw, BigInteger fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return new BigInteger(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String sanitizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        return prefix.replaceAll("[^a-zA-Z0-9_]", "");
    }

    private record ConnectionWrapper(Connection connection, boolean closeOnExit) implements AutoCloseable {
        @Override
        public void close() throws SQLException {
            if (closeOnExit && connection != null) {
                connection.close();
            }
        }
    }
}
