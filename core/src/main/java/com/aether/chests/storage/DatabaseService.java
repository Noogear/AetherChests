package com.aether.chests.storage;

import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.database.DatabaseType;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;
import com.aether.database.SqlDialect;
import com.aether.loop.BackgroundIoExecutor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.PluginConfig;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigInteger;
import java.sql.Connection;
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
import java.util.logging.Level;

/**
 * Asynchronous chest persistence layer backed by {@link AetherDatabase}.
 */
public final class DatabaseService {

    private final JavaPlugin plugin;
    private final PluginConfig config;

    private BackgroundIoExecutor dbExecutor;
    private AetherDatabase database;
    private String tableName;
    private DatabaseType databaseType;
    private final ConcurrentHashMap<BlockPos, Long> quarantined = new ConcurrentHashMap<>();

    public DatabaseService(JavaPlugin plugin, PluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void initialize() throws SQLException {
        DatabaseConfig libConfig = config.database().withDefaultPrefix("aetherchests_");
        this.databaseType = libConfig.databaseType();
        this.database = new AetherDatabase(plugin.getDataFolder().toPath(), libConfig, "AetherChestsPool");
        this.tableName = database.table("chests");
        this.dbExecutor = databaseType == DatabaseType.SQLITE
                ? new BackgroundIoExecutor("AetherChests-SQLite", 1)
                : new BackgroundIoExecutor("AetherChests-SQL", 2);

        this.database.initialize();
        migrateSchema();
    }

    private void migrateSchema() throws SQLException {
        SchemaMigrator.migrate(database, List.of(
                new SchemaMigration() {
                    @Override
                    public int version() {
                        return 1;
                    }

                    @Override
                    public void apply(Connection conn, SqlDialect dialect, String prefix) throws SQLException {
                        String blob = dialect.longBlobType();
                        String createSql = switch (dialect) {
                            case SQLITE -> """
                                CREATE TABLE IF NOT EXISTS %s (
                                    location TEXT PRIMARY KEY,
                                    world TEXT NOT NULL,
                                    chunk_x INTEGER NOT NULL,
                                    chunk_z INTEGER NOT NULL,
                                    placer TEXT NOT NULL,
                                    placer_name TEXT,
                                    profile_id TEXT NOT NULL,
                                    chest_type TEXT NOT NULL,
                                    pages_data %s,
                                    storage_item %s,
                                    storage_amount TEXT,
                                    storage_max_amount TEXT,
                                    linked_parent TEXT,
                                    linked_state INTEGER NOT NULL DEFAULT 0,
                                    lifecycle_state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                                    quarantined_at BIGINT NOT NULL DEFAULT 0,
                                    quarantine_reason VARCHAR(64) NOT NULL DEFAULT '',
                                    updated_at BIGINT NOT NULL
                                )
                                """.formatted(tableName, blob, blob);
                            case POSTGRESQL -> """
                                CREATE TABLE IF NOT EXISTS %s (
                                    location VARCHAR(191) PRIMARY KEY,
                                    world VARCHAR(64) NOT NULL,
                                    chunk_x INTEGER NOT NULL,
                                    chunk_z INTEGER NOT NULL,
                                    placer VARCHAR(36) NOT NULL,
                                    placer_name VARCHAR(32),
                                    profile_id VARCHAR(64) NOT NULL,
                                    chest_type VARCHAR(32) NOT NULL,
                                    pages_data %s,
                                    storage_item %s,
                                    storage_amount VARCHAR(128),
                                    storage_max_amount VARCHAR(128),
                                    linked_parent VARCHAR(191),
                                    linked_state SMALLINT NOT NULL DEFAULT 0,
                                    lifecycle_state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                                    quarantined_at BIGINT NOT NULL DEFAULT 0,
                                    quarantine_reason VARCHAR(64) NOT NULL DEFAULT '',
                                    updated_at BIGINT NOT NULL
                                )
                                """.formatted(tableName, blob, blob);
                            case MYSQL, MARIADB -> """
                                CREATE TABLE IF NOT EXISTS %s (
                                    location VARCHAR(191) PRIMARY KEY,
                                    world VARCHAR(64) NOT NULL,
                                    chunk_x INT NOT NULL,
                                    chunk_z INT NOT NULL,
                                    placer VARCHAR(36) NOT NULL,
                                    placer_name VARCHAR(32),
                                    profile_id VARCHAR(64) NOT NULL,
                                    chest_type VARCHAR(32) NOT NULL,
                                    pages_data %s,
                                    storage_item %s,
                                    storage_amount VARCHAR(128),
                                    storage_max_amount VARCHAR(128),
                                    linked_parent VARCHAR(191),
                                    linked_state TINYINT NOT NULL DEFAULT 0,
                                    lifecycle_state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                                    quarantined_at BIGINT NOT NULL DEFAULT 0,
                                    quarantine_reason VARCHAR(64) NOT NULL DEFAULT '',
                                    updated_at BIGINT NOT NULL
                                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                                """.formatted(tableName, blob, blob);
                        };
                        try (Statement st = conn.createStatement()) {
                            st.execute(createSql);
                            String index = dialect == SqlDialect.MYSQL || dialect == SqlDialect.MARIADB
                                    ? "idx_chunk" : "idx_" + tableName + "_chunk";
                            SchemaMigrator.ensureIndex(conn, dialect, tableName, index, false, "world", "chunk_x", "chunk_z");
                        }
                    }
                }
        ));
    }

    public Map<ChunkKey, Map<BlockPos, UnloadedChestData>> loadAllUnloaded() throws SQLException {
        Map<ChunkKey, Map<BlockPos, UnloadedChestData>> byChunk = new ConcurrentHashMap<>();
        quarantined.clear();

        String sql = "SELECT location, placer, placer_name, profile_id, pages_data, storage_item, storage_amount, storage_max_amount, linked_parent, linked_state, lifecycle_state, quarantined_at FROM "
                + tableName + " WHERE lifecycle_state<>'PURGED'";
        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String locRaw = rs.getString("location");
                    BlockPos pos;
                    try {
                        pos = BlockPos.deserialize(locRaw);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("Skipping malformed chest location in DB: " + locRaw);
                        continue;
                    }

                    if ("QUARANTINED".equals(rs.getString("lifecycle_state"))) {
                        quarantined.put(pos, rs.getLong("quarantined_at"));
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
                    BlockPos linkedParent = parseOptionalPos(rs.getString("linked_parent"));
                    LinkState linkState = LinkState.fromOrdinal(rs.getInt("linked_state"));

                    UnloadedChestData data = new UnloadedChestData(
                            pos, placer, placerName, profile, pagesData, storageItem, storageAmount, storageMax, linkedParent, linkState
                    );
                    byChunk.computeIfAbsent(pos.chunkKey(), k -> new ConcurrentHashMap<>()).put(pos, data);
                }
            }
        });


        return byChunk;
    }

    public boolean isQuarantined(BlockPos position) { return quarantined.containsKey(position); }

    public Map<BlockPos, Long> quarantined() { return Map.copyOf(quarantined); }

    public void quarantine(ChestSnapshot snapshot) {
        BlockPos position = snapshot.position();
        long timestamp = System.currentTimeMillis();
        if (quarantined.putIfAbsent(position, timestamp) != null) return;
        saveBatchAsync(List.of(snapshot)).thenCompose(ignored ->
                setLifecycle(position, "ACTIVE", "QUARANTINED", timestamp, "missing-block"))
                .exceptionally(error -> {
                    plugin.getLogger().log(Level.SEVERE, "Could not persist quarantined chest " + position, error);
                    return false;
                });
    }

    public CompletableFuture<Boolean> restore(BlockPos position) {
        return setLifecycle(position, "QUARANTINED", "ACTIVE", 0, "").thenApply(changed -> {
            if (changed) quarantined.remove(position);
            return changed;
        });
    }

    public CompletableFuture<Boolean> purge(BlockPos position) {
        return setLifecycle(position, "QUARANTINED", "PURGED", 0, "operator-purge").thenApply(changed -> {
            if (changed) quarantined.remove(position);
            return changed;
        });
    }

    private CompletableFuture<Boolean> setLifecycle(BlockPos position, String previous, String next, long at, String reason) {
        return database.queryAsync(dbExecutor, connection -> {
            String clearPayload = "PURGED".equals(next)
                    ? ",pages_data=NULL,storage_item=NULL,storage_amount=NULL,linked_parent=NULL" : "";
            try (var update = connection.prepareStatement("UPDATE " + tableName
                    + " SET lifecycle_state=?,quarantined_at=?,quarantine_reason=?" + clearPayload
                    + " WHERE location=? AND lifecycle_state=?")) {
                update.setString(1, next);
                update.setLong(2, at);
                update.setString(3, reason);
                update.setString(4, position.serialize());
                update.setString(5, previous);
                return update.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Void> saveNewChest(ChestSnapshot snapshot) {
        return setLifecycle(snapshot.position(), "PURGED", "ACTIVE", 0, "")
                .thenCompose(ignored -> saveBatchAsync(List.of(snapshot)));
    }

    public CompletableFuture<Void> saveBatchAsync(List<ChestSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<ChestSnapshot> pending = List.copyOf(snapshots);
        return CompletableFuture.runAsync(() -> {
            var batches = pending.stream().gather(java.util.stream.Gatherers.windowFixed(256)).iterator();
            while (batches.hasNext()) {
                saveBatchBlocking(batches.next());
            }
        }, dbExecutor);
    }

    private void saveBatchBlocking(List<ChestSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return;
        }
        String sql = database.dialect().upsertSql(
                tableName,
                List.of("location", "world", "chunk_x", "chunk_z", "placer", "placer_name", "profile_id", "chest_type",
                        "pages_data", "storage_item", "storage_amount", "storage_max_amount", "linked_parent", "linked_state", "updated_at"),
                List.of("location"),
                List.of("placer", "placer_name", "profile_id", "chest_type", "pages_data",
                        "storage_item", "storage_amount", "storage_max_amount", "linked_parent", "linked_state", "updated_at")
        );

        long now = System.currentTimeMillis();
        try {
            database.executeTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (ChestSnapshot s : snapshots) {
                        BlockPos pos = s.position();
                        ChunkKey chunk = pos.chunkKey();
                        ps.setString(1, pos.serialize());
                        ps.setString(2, pos.world());
                        ps.setInt(3, chunk.chunkX());
                        ps.setInt(4, chunk.chunkZ());
                        ps.setString(5, s.placerUuid());
                        ps.setString(6, s.placerName());
                        ps.setString(7, s.profileId());
                        ps.setString(8, s.chestType().name());
                        ps.setBytes(9, s.pagesData());
                        ps.setBytes(10, s.storageItemDataReadOnly());
                        ps.setString(11, s.storageAmount());
                        ps.setString(12, s.storageMaxAmount());
                        ps.setString(13, s.linkedParent() == null ? null : s.linkedParent().serialize());
                        ps.setInt(14, s.linkState() == null ? 0 : s.linkState().ordinal());
                        ps.setLong(15, now);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            });
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.SEVERE, "Failed to save batch of " + snapshots.size() + " chests", ex);
            throw new java.util.concurrent.CompletionException(ex);
        }
    }

    public CompletableFuture<Void> deleteAsync(BlockPos pos) {
        return deleteBatchAsync(List.of(pos.serialize()));
    }

    public CompletableFuture<Void> deleteBatchAsync(List<String> serializedLocations) {
        if (serializedLocations.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return database.transactionAsync(dbExecutor, conn -> {
            String sql = "DELETE FROM " + tableName + " WHERE location = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                var batches = serializedLocations.stream().gather(java.util.stream.Gatherers.windowFixed(256)).iterator();
                while (batches.hasNext()) {
                    for (String loc : batches.next()) {
                        ps.setString(1, loc);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
        }).exceptionally(ex -> {
            plugin.getLogger().log(Level.SEVERE, "Failed to delete chest rows", ex);
            return null;
        });
    }

    public void close() {
        if (dbExecutor != null) {
            dbExecutor.shutdownAndAwait(15_000L);
        }
        if (database != null) {
            database.close();
        }
    }

    private static BlockPos parseOptionalPos(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return BlockPos.deserialize(raw);
        } catch (Exception ignored) {
            return null;
        }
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
}
