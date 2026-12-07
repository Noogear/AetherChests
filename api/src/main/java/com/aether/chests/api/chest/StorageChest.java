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

    /// Atomically consumes a previously quoted quantity of the same item.
    boolean consumeForSale(ItemStack expected, int amount);
}
