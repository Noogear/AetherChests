package com.aether.chests.api.chest;

import org.bukkit.inventory.ItemStack;

/// Multi-page or single-page custom chest container.
public interface RegularChest extends AetherChest {

    /// Returns the number of storage slots (excluding navigation bar slots) on the given page.
    int getUsablePageSize(int pageIndex);

    /// Atomically consumes a quoted stack only if the slot still matches and has the quoted amount.
    boolean consumeSlotForSale(int pageIndex, int slot, ItemStack expected, int amount);
}
