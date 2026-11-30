package com.aether.chests.listener;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.util.BlockPosKey;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * Handles binding an unbound linked chest item in hand to a clicked parent chest (with transitive root resolution).
 */
public final class LinkedChestListener implements Listener {

    private final AetherChestsPlugin plugin;

    public LinkedChestListener(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLeftClickBind(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack handItem = player.getInventory().getItemInMainHand();
        ChestProfile linkedProfile = plugin.getChestManager().resolveProfileFromItem(handItem);
        if (linkedProfile == null || linkedProfile.chestType() != ChestType.LINKED_CHEST) {
            return;
        }
        // Only bind items that are still unbound so already-bound linked chests can break blocks normally.
        if (plugin.getChestManager().resolveLinkedParentFromItem(handItem) != null) {
            return;
        }

        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        AbstractAetherChest clickedChest = plugin.getChestManager().getChest(clicked.getLocation());
        if (clickedChest == null) {
            return;
        }

        event.setCancelled(true);
        if (clickedChest.isLinkedInvalidated() || clickedChest.isPendingDestroy()) {
            plugin.getMessageService().send(player, "linked.parent-missing");
            return;
        }

        AbstractAetherChest rootParent = clickedChest.resolveBackingChest();
        if (rootParent == null || rootParent.isRemoved() || rootParent instanceof LinkedAetherChest) {
            plugin.getMessageService().send(player, "linked.parent-missing");
            return;
        }

        clickedChest.refreshOwnerChain(player);

        if (plugin.getPluginConfig().linkedChest().ownerOnlyBind()
                && !player.hasPermission("aetherchests.bypass.owner")
                && !rootParent.isOwnedBy(player.getUniqueId())) {
            plugin.getMessageService().send(
                    player,
                    "linked.not-owner",
                    Placeholder.unparsed("owner", rootParent.resolveOwnerDisplayName())
            );
            return;
        }

        if (plugin.getPluginConfig().linkedChest().requireParentContainerPermission()
                && !plugin.getProtectionService().canOpenContainer(player, clicked, event.getBlockFace())) {
            plugin.getMessageService().send(player, "chest.protection-no-permission");
            return;
        }

        BlockPosKey parentPos = rootParent.getPosition();
        ChestProfile parentProfile = rootParent.getProfile();
        ItemStack boundSingle = plugin.getChestManager().createBoundLinkedChestItem(
                linkedProfile,
                parentPos,
                parentProfile,
                rootParent.resolveOwnerDisplayName()
        );

        if (handItem.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(boundSingle);
        } else {
            handItem.setAmount(handItem.getAmount() - 1);
            ItemUtil.dropOrCollect(
                    player,
                    List.of(boundSingle),
                    true,
                    player.getLocation(),
                    plugin.getStackerProvider()
            );
        }

        TagResolver placeholders = TagResolver.builder()
                .resolver(Placeholder.component("parent", parentProfile.displayName()))
                .resolver(Placeholder.unparsed("owner", rootParent.resolveOwnerDisplayName()))
                .resolver(Placeholder.unparsed("parent_owner", rootParent.resolveOwnerDisplayName()))
                .resolver(Placeholder.unparsed("world", parentPos.worldName()))
                .resolver(Placeholder.unparsed("x", String.valueOf(parentPos.x())))
                .resolver(Placeholder.unparsed("y", String.valueOf(parentPos.y())))
                .resolver(Placeholder.unparsed("z", String.valueOf(parentPos.z())))
                .build();
        plugin.getMessageService().send(player, "linked.bound", placeholders);
    }
}
