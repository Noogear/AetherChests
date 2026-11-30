package com.aether.chests.platform;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * Opaque zero-copy handle wrapping a native immutable single-item template without exposing
 * {@code net.minecraft.world.item.ItemStack} to core modules.
 */
public interface NativeItemTemplate {

    boolean isEmpty();

    int maxStackSize();

    /**
     * Returns the underlying native item singleton (used for identity-based {@code Reference2ObjectOpenHashMap} indexing).
     */
    @Nullable Object itemIdentity();

    /**
     * Returns the raw wrapped native stack instance (1-count immutable template).
     */
    Object nativeStack();

    boolean matchesNativeStack(@Nullable Object candidateNativeStack);

    Object copyWithCount(int count);

    /**
     * Copies this template capped to its natural max stack size for virtual hopper pull inspection.
     */
    Object copyCappedToMaxStack(BigInteger availableAmount);

    ItemStack toBukkitCopy();
}
