package com.aether.chests.platform;

import net.minecraft.world.item.Item;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * Immutable 1-count Mojang {@link net.minecraft.world.item.ItemStack} template handle
 * providing identity hashing and zero-copy matching.
 */
public interface NativeItemTemplate {

    boolean isEmpty();

    int maxStackSize();

    /**
     * Returns the underlying native {@link Item} singleton (used for identity-based {@code Reference2ObjectOpenHashMap} indexing).
     */
    @Nullable Item itemIdentity();

    /**
     * Returns the wrapped native stack instance (1-count immutable template).
     */
    net.minecraft.world.item.ItemStack nativeStack();

    boolean matchesNativeStack(@Nullable net.minecraft.world.item.ItemStack candidateNativeStack);

    net.minecraft.world.item.ItemStack copyWithCount(int count);

    /**
     * Copies this template capped to its natural max stack size for virtual hopper pull inspection.
     */
    net.minecraft.world.item.ItemStack copyCappedToMaxStack(BigInteger availableAmount);

    ItemStack toBukkitCopy();
}
