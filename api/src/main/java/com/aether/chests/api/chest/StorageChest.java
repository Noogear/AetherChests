package com.aether.chests.api.chest;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * Infinite single-item storage unit backed by {@link BigInteger}.
 */
public interface StorageChest extends AetherChest {

    ItemStack getStoredItem();

    void setStoredItem(@Nullable ItemStack itemStack);

    BigInteger getAmount();

    void setAmount(BigInteger amount);

    BigInteger getMaxAmount();

    void setMaxAmount(BigInteger maxAmount);

    void refreshDisplay();

    /** Returns whether excess items deposited via normal hoppers/auto-pickup are voided. */
    boolean isVoidExcess();

    /**
     * Checks whether this storage unit has actual physical remaining capacity for {@code count}
     * units of {@code candidate} without voiding overflow.
     */
    boolean canAcceptStrictly(ItemStack candidate, int count);

    /**
     * Atomically deposits up to {@code requestedAmount} units of {@code candidate} without ever
     * voiding excess items, returning the exact count actually stored.
     */
    int depositStrictly(ItemStack candidate, int requestedAmount);

    /**
     * Atomically withdraws up to {@code requestedAmount} units matching {@code expected}
     * (unbounded by single-stack size), returning the exact count removed.
     */
    int withdrawStrictly(ItemStack expected, int requestedAmount);

    /** Atomically consumes a previously quoted quantity of the same item. */
    boolean consumeForSale(ItemStack expected, int amount);
}
