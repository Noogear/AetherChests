package com.aether.chests.platform;

import org.bukkit.inventory.ItemStack;

/**
 * Non-empty slot snapshot extracted directly from native container storage.
 */
public record SlotItemSnapshot(int pageIndex, int slot, ItemStack stack) {
}
