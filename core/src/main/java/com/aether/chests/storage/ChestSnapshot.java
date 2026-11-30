package com.aether.chests.storage;

import com.aether.chests.api.chest.ChestType;
import com.aether.chests.util.BlockPosKey;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable snapshot taken lock-free so database serialization/writes happen off-thread.
 */
public record ChestSnapshot(
        BlockPosKey position,
        String placerUuid,
        @Nullable String placerName,
        String profileId,
        ChestType chestType,
        byte[] pagesData,
        byte[] storageItemData,
        String storageAmount,
        String storageMaxAmount,
        @Nullable BlockPosKey linkedParent,
        LinkState linkState
) {
}
