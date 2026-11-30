package com.aether.chests.platform;

import com.aether.chests.chest.AbstractAetherChest;
import org.bukkit.inventory.InventoryHolder;

/**
 * Bukkit {@link InventoryHolder} implemented by every page inventory of an AetherChest.
 */
public interface AetherInventoryHolder extends InventoryHolder {

    AbstractAetherChest getChest();

    int getPageIndex();

    PageContainer getPageContainer();
}
