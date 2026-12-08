package com.aether.chests.storage;

import com.aether.chests.api.chest.ChestType;
import com.aether.database.SqlCodec;
import com.aether.database.SqlDialect;
import com.aether.database.UuidStorageMode;
import com.aether.database.annotation.BlobSize;
import com.aether.database.annotation.Codec;
import com.aether.database.annotation.Column;
import com.aether.database.annotation.Embedded;
import com.aether.database.annotation.EnumMode;
import com.aether.database.annotation.Id;
import com.aether.database.annotation.Index;
import com.aether.database.annotation.Table;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Table("chests")
@Index(name = "chunk", columns = {"world_name", "chunk_x", "chunk_z"})
record ChestRow(
        @Id @Codec(PositionCodec.class) BlockPos location,
        @Embedded ChunkKey chunk,
        UUID placer,
        @Nullable @Column(length = 32) String placerName,
        @Column(length = 64) String profileId,
        ChestType chestType,
        @Nullable @Column(blob = BlobSize.LONG) byte[] pagesData,
        @Nullable @Column(blob = BlobSize.LONG) byte[] storageItem,
        @Nullable BigInteger storageAmount,
        @Nullable BigInteger storageMaxAmount,
        @Nullable @Codec(PositionCodec.class) BlockPos linkedParent,
        @Column(enumMode = EnumMode.ORDINAL) LinkState linkedState,
        @Column(length = 16, updatable = false) String lifecycleState,
        @Column(updatable = false) long quarantinedAt,
        @Column(length = 64, updatable = false) String quarantineReason,
        long updatedAt
) {
    static ChestRow from(ChestSnapshot snapshot, long now, String state, long quarantinedAt, String reason) {
        var position = snapshot.position();
        return new ChestRow(position, position.chunkKey(), UUID.fromString(snapshot.placerUuid()),
                snapshot.placerName(), snapshot.profileId(), snapshot.chestType(), snapshot.pagesData(),
                snapshot.storageItemDataReadOnly(), number(snapshot.storageAmount()), number(snapshot.storageMaxAmount()),
                snapshot.linkedParent(), snapshot.linkState() == null ? LinkState.ACTIVE : snapshot.linkState(),
                state, quarantinedAt, reason, now);
    }

    private static BigInteger number(String value) {
        return value == null ? null : new BigInteger(value);
    }

    public static final class PositionCodec implements SqlCodec<BlockPos> {
        @Override public String sqlType(SqlDialect dialect, UuidStorageMode uuidMode) { return "VARCHAR(191)"; }

        @Override
        public void write(PreparedStatement ps, int index, BlockPos position) throws SQLException {
            ps.setString(index, position == null ? null : position.serialize());
        }

        @Override
        public BlockPos read(ResultSet rs, int index) throws SQLException {
            String value = rs.getString(index);
            return value == null ? null : BlockPos.deserialize(value);
        }
    }
}
