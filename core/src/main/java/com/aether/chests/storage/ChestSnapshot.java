package com.aether.chests.storage;

import com.aether.chests.api.chest.ChestType;
import com.aether.runtime.spatial.BlockPos;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable snapshot taken lock-free so database serialization/writes happen off-thread.
 */
public record ChestSnapshot(
        BlockPos position,
        String placerUuid,
        @Nullable String placerName,
        String profileId,
        ChestType chestType,
        byte[] pagesData,
        byte[] storageItemData,
        String storageAmount,
        String storageMaxAmount,
        @Nullable BlockPos linkedParent,
        LinkState linkState
) {
    @Override
    public byte[] storageItemData() {
        return storageItemData == null ? null : storageItemData.clone();
    }

    byte[] storageItemDataReadOnly() {
        return storageItemData;
    }
}
