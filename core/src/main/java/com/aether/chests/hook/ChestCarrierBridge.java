package com.aether.chests.hook;

import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Decoupled soft-dependency bridge for alternative block carriers such as CraftEngine.
 */
public interface ChestCarrierBridge {

    ChestCarrierBridge NOOP = new ChestCarrierBridge() {};

    default boolean isAvailable() {
        return false;
    }

    default boolean isReadyForValidation() {
        return true;
    }

    default boolean isCustomChestBlock(@Nullable Block block) {
        return false;
    }

    default boolean isCustomBlockItem(@Nullable ItemStack itemStack) {
        return false;
    }

    default void syncOpenState(AbstractAetherChest chest, boolean open) {
    }

    default void playOpenSound(Location location) {
    }

    default void playCloseSound(Location location) {
    }

    default @Nullable ItemStack createCustomItem(ChestProfile profile, int amount) {
        return null;
    }

    default boolean placeCustomChestBlock(Location location, String blockId, float playerYaw) {
        return false;
    }

    default boolean removeCustomBlock(Location location) {
        return false;
    }

    default void bindCustomChest(Location location, AbstractAetherChest chest) {
    }

    default void onAetherChestsEnable() {
    }

    default void onAetherChestsDisable() {
    }

    default void onProfileConfigReload() {
    }

    default void syncTickerState(AbstractAetherChest chest) {
    }
}
