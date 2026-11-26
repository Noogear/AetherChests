package com.aetherchests.api.chest;

import com.aetherchests.api.model.ChestProfile;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;

/**
 * Base contract for placed AetherChests instances.
 */
public interface AetherChest {

    UUID getPlacer();

    Location getLocation();

    ChestProfile getProfile();

    ChestType getChestType();

    Inventory getPage(int page);

    Inventory[] getPages();

    int getPagesAmount();

    int getPageIndex(Inventory inventory);

    void openPage(Player player, int page);

    Map<Integer, ItemStack> addItems(ItemStack... items);

    void removeItem(int amountToRemove, ItemStack template);

    void markDirty();

    boolean isRemoved();
}
