package com.aether.chests.storage;

import com.aether.chests.api.chest.ChestType;
import com.aether.database.AetherDatabase;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;
import com.aether.database.TableRepo;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigInteger;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import com.aether.chests.config.PluginConfig;

import static com.aether.chests.storage.ChestRowTable.*;

public final class DatabaseService {
    private final JavaPlugin plugin;
    private final PluginConfig config;
    private final ConcurrentHashMap<BlockPos, Long> quarantined = new ConcurrentHashMap<>();
    private AetherDatabase database;
    private TableRepo<ChestRow, BlockPos> chests;
    private String placementSql;

    public DatabaseService(JavaPlugin plugin, PluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void initialize() throws SQLException {
        database = AetherDatabase.builder(plugin.getDataFolder().toPath(),
                config.database().withDefaultPrefix("aetherchests_").withSqliteForeignKeys(false))
                .poolName("AetherChestsPool").build();
        try {
            database.initialize();
            SchemaMigrator.migrate(database, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(INSTANCE))));
            chests = database.repo(INSTANCE);
            placementSql = placementSql();
        } catch (SQLException | RuntimeException ex) {
            database.close();
            throw ex;
        }
    }

    private String placementSql() {
        String table = database.table(INSTANCE.name());
        String sql = chests.upsertSql();
        int start = sql.indexOf("VALUES (") + "VALUES (".length();
        int end = sql.indexOf(')', start);
        return sql.substring(0, start) + "{{:row.*}}" + sql.substring(end)
                + ", quarantined_at = CASE WHEN " + table + ".lifecycle_state = 'PURGED' THEN 0 ELSE " + table + ".quarantined_at END"
                + ", quarantine_reason = CASE WHEN " + table + ".lifecycle_state = 'PURGED' THEN '' ELSE " + table + ".quarantine_reason END"
                + ", lifecycle_state = CASE WHEN " + table + ".lifecycle_state = 'PURGED' THEN 'ACTIVE' ELSE " + table + ".lifecycle_state END";
    }

    public Map<ChunkKey, Map<BlockPos, UnloadedChestData>> loadAllUnloaded() throws SQLException {
        Map<ChunkKey, Map<BlockPos, UnloadedChestData>> byChunk = new ConcurrentHashMap<>();
        quarantined.clear();
        return database.read(session -> {
            session.select(INSTANCE).where(LIFECYCLE_STATE.ne("PURGED")).forEach(row -> {
                var position = row.location();
                if ("QUARANTINED".equals(row.lifecycleState())) {
                    quarantined.put(position, row.quarantinedAt());
                }
                var profile = config.profile(row.profileId());
                if (profile == null) {
                    plugin.getLogger().warning("Chest at " + position + " references missing profile '" + row.profileId() + "', skipping.");
                    return;
                }
                var amount = row.storageAmount() == null ? BigInteger.ZERO : row.storageAmount();
                var max = row.storageMaxAmount();
                if (max == null) {
                    max = profile.chestType() == ChestType.STORAGE_UNIT ? profile.storage().maxAmount() : BigInteger.valueOf(-1);
                }
                var data = new UnloadedChestData(position, row.placer(), row.placerName(), profile, row.pagesData(),
                        row.storageItem(), amount, max, row.linkedParent(), row.linkedState());
                byChunk.computeIfAbsent(row.chunk(), ignored -> new ConcurrentHashMap<>()).put(position, data);
            });
            return byChunk;
        });
    }

    public boolean isQuarantined(BlockPos position) { return quarantined.containsKey(position); }

    public Map<BlockPos, Long> quarantined() { return Map.copyOf(quarantined); }

    public void quarantine(ChestSnapshot snapshot) {
        BlockPos position = snapshot.position();
        long timestamp = System.currentTimeMillis();
        if (quarantined.putIfAbsent(position, timestamp) != null) {
            return;
        }
        ChestRow row = ChestRow.from(snapshot, timestamp, "QUARANTINED", timestamp, "missing-block");
        database.transactionAsync(tx -> {
            tx.repo(INSTANCE).upsert(row);
            updateLifecycle(tx, position, "ACTIVE", "QUARANTINED", timestamp, "missing-block");
            return null;
        }).exceptionally(error -> {
            quarantined.remove(position, timestamp);
            plugin.getLogger().log(Level.SEVERE, "Could not persist quarantined chest " + position, error);
            return null;
        });
    }

    public CompletableFuture<Boolean> restore(BlockPos position) {
        return setLifecycle(position, "ACTIVE", "").thenApply(changed -> {
            if (changed) quarantined.remove(position);
            return changed;
        });
    }

    public CompletableFuture<Boolean> purge(BlockPos position) {
        return setLifecycle(position, "PURGED", "operator-purge").thenApply(changed -> {
            if (changed) quarantined.remove(position);
            return changed;
        });
    }

    private CompletableFuture<Boolean> setLifecycle(BlockPos position, String next, String reason) {
        return database.writeGroupedAsync(session -> updateLifecycle(session, position, "QUARANTINED", next, 0, reason));
    }

    private static boolean updateLifecycle(com.aether.database.SqlWriteSession session, BlockPos position,
                                           String previous, String next, long at, String reason) throws SQLException {
        var query = session.update(INSTANCE)
                .set(LIFECYCLE_STATE, next)
                .set(QUARANTINED_AT, at)
                .set(QUARANTINE_REASON, reason);
        if ("PURGED".equals(next)) {
            query.set(PAGES_DATA, null)
                    .set(STORAGE_ITEM, null)
                    .set(STORAGE_AMOUNT, null)
                    .set(LINKED_PARENT, null);
        }
        return query.where(LOCATION.eq(position).and(LIFECYCLE_STATE.eq(previous))).execute() == 1;
    }

    public CompletableFuture<Void> saveNewChest(ChestSnapshot snapshot) {
        var row = ChestRow.from(snapshot, System.currentTimeMillis(), "ACTIVE", 0, "");
        return database.writeGroupedVoidAsync(session -> session.exec(placementSql).bindRecord("row", row, INSTANCE).execute());
    }

    public CompletableFuture<Void> saveBatchAsync(List<ChestSnapshot> snapshots) {
        long now = System.currentTimeMillis();
        return chests.upsertBatchAsyncOwned(snapshots.stream().map(s -> ChestRow.from(s, now, "ACTIVE", 0, "")).toList());
    }

    public CompletableFuture<Void> deleteAsync(BlockPos position) {
        return chests.deleteByIdGroupedAsync(position)
                .<Void>thenApply(_ -> null)
                .exceptionally(ex -> {
                    plugin.getLogger().log(Level.SEVERE, "Failed to delete chest row " + position, ex);
                    return null;
                });
    }

    public CompletableFuture<Void> deleteBatchAsync(List<String> serializedLocations) {
        return deletePositions(serializedLocations.stream().map(BlockPos::deserialize).toList());
    }

    private CompletableFuture<Void> deletePositions(List<BlockPos> positions) {
        if (positions.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return chests.deleteBatchByIdsAsyncOwned(positions).exceptionally(ex -> {
            plugin.getLogger().log(Level.SEVERE, "Failed to delete chest rows", ex);
            return null;
        });
    }

    public void close() {
        if (database != null) {
            database.close();
        }
    }
}
