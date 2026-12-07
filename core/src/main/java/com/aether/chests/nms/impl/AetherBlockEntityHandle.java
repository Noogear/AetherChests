package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.PageContainer;
import io.papermc.paper.adventure.PaperAdventure;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.bukkit.plugin.Plugin;

/**
 * Versioned NMS extension of {@link BlockEntityHandle} for custom chest and barrel block entities.
 */
public interface AetherBlockEntityHandle extends BlockEntityHandle {

    AbstractAetherChest getChest();

    void startOpenPlayer(Player player);

    void stopOpenPlayer(Player player);

    static Component resolveDisplayName(AbstractAetherChest chest) {
        return PaperAdventure.asVanilla(chest.getPageTitle(0));
    }

    static AbstractContainerMenu openInitialMenu(
            Plugin plugin,
            int containerId,
            Inventory playerInventory,
            AetherBlockEntityHandle handle
    ) {
        AbstractAetherChest chest = handle.getChest();
        chest.prepareForMenuOpen();
        PageContainer page = chest.getPageContainer(0);
        AbstractContainerMenu menu = NativeChestPlatform.createMenu(
                plugin,
                containerId,
                playerInventory,
                (CraftAetherInventory) page.getBukkitInventory()
        );
        handle.startOpenPlayer(playerInventory.player);
        chest.wakeOpenParticlesIfNeeded();
        return menu;
    }
}
