package com.aether.chests.storage;

import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.util.BlockPosKey;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.UUID;

/**
 * Lazy-loaded chest record awaiting chunk activation or parent resident resolution.
 */
public record UnloadedChestData(
        BlockPosKey position,
        UUID placer,
        @Nullable String placerName,
        ChestProfile profile,
        byte[] pagesData,
        byte[] storageItemData,
        BigInteger storageAmount,
        BigInteger storageMaxAmount,
        @Nullable BlockPosKey linkedParent,
        LinkState linkState
) {

    public static UnloadedChestData fromSnapshot(ChestSnapshot snapshot, ChestProfile profile) {
        BigInteger amount;
        try {
            amount = snapshot.storageAmount() == null || snapshot.storageAmount().isBlank()
                    ? BigInteger.ZERO
                    : new BigInteger(snapshot.storageAmount().trim());
        } catch (NumberFormatException ex) {
            amount = BigInteger.ZERO;
        }
        BigInteger max;
        try {
            max = snapshot.storageMaxAmount() == null || snapshot.storageMaxAmount().isBlank()
                    ? BigInteger.valueOf(-1)
                    : new BigInteger(snapshot.storageMaxAmount().trim());
        } catch (NumberFormatException ex) {
            max = BigInteger.valueOf(-1);
        }
        return new UnloadedChestData(
                snapshot.position(),
                UUID.fromString(snapshot.placerUuid()),
                snapshot.placerName(),
                profile,
                snapshot.pagesData(),
                snapshot.storageItemData(),
                amount,
                max,
                snapshot.linkedParent(),
                snapshot.linkState() == null ? LinkState.ACTIVE : snapshot.linkState()
        );
    }

    public UnloadedChestData withLinkState(LinkState updatedState) {
        return new UnloadedChestData(
                position,
                placer,
                placerName,
                profile,
                pagesData,
                storageItemData,
                storageAmount,
                storageMaxAmount,
                updatedState == LinkState.ACTIVE ? linkedParent : null,
                updatedState
        );
    }
}
