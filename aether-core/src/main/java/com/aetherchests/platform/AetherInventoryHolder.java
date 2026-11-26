package com.aetherchests.platform;

import com.aetherchests.chest.AbstractAetherChest;
import org.bukkit.inventory.InventoryHolder;

/**
 * Bukkit {@link InventoryHolder} implemented by every page inventory of an AetherChest.
 */
public interface AetherInventoryHolder extends InventoryHolder {

    AbstractAetherChest getChest();

    int getPageIndex();

    PageContainer getPageContainer();
}
