package com.aether.chests.api.chest;

import com.aether.chests.api.model.ChestProfile;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * Base contract for placed AetherChests instances.
 */
public interface AetherChest {

    String UNKNOWN_OWNER_NAME = "未知";

    UUID getPlacer();

    @Nullable String getPlacerName();

    default String getOwnerName() {
        String name = getPlacerName();
        return name != null && !name.isBlank() ? name : UNKNOWN_OWNER_NAME;
    }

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

    long contentRevision();

    boolean isOwnedBy(UUID playerId);

    /// Returns the live storage target of a linked chest, or this chest for a local container.
    @Nullable AetherChest resolveBackingChest();

}
