package com.aether.chests.listener;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.config.MainConfig;
import com.aether.runtime.spatial.BlockPos;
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
    public void onLinkedItemInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action == Action.PHYSICAL) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack handItem = player.getInventory().getItemInMainHand();
        ChestProfile linkedProfile = plugin.getChestManager().resolveProfileFromItem(handItem);
        if (linkedProfile == null || linkedProfile.chestType() != ChestType.LINKED_CHEST) {
            return;
        }

        MainConfig.LinkedChestSettings cfg = plugin.getPluginConfig().linkedChest();
        BlockPos existingParent = plugin.getChestManager().resolveLinkedParentFromItem(handItem);
        if (existingParent != null) {
            if (matchesTrigger(action, player.isSneaking(), cfg.unbindTrigger())) {
                event.setCancelled(true);
                ItemStack unboundSingle = plugin.getChestManager().createUnboundLinkedChestItem(linkedProfile, 1);
                if (handItem.getAmount() <= 1) {
                    player.getInventory().setItemInMainHand(unboundSingle);
                } else {
                    handItem.setAmount(handItem.getAmount() - 1);
                    ItemUtil.dropOrCollect(player, List.of(unboundSingle), true, player.getLocation(), plugin.getStackerProvider());
                }
                plugin.getPluginConfig().sounds().linkUnbind().play(player);
                plugin.getMessageService().send(player, "linked.unbound-action");
                return;
            }
            if (!cfg.allowRebind()) {
                return;
            }
        }

        if (!matchesTrigger(action, player.isSneaking(), cfg.bindTrigger())) {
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

        if (!rootParent.getProfile().interaction().linkable()) {
            plugin.getMessageService().send(player, "linked.not-linkable");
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

        BlockPos parentPos = rootParent.getPosition();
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
                .resolver(Placeholder.unparsed("world", parentPos.world()))
                .resolver(Placeholder.unparsed("x", String.valueOf(parentPos.x())))
                .resolver(Placeholder.unparsed("y", String.valueOf(parentPos.y())))
                .resolver(Placeholder.unparsed("z", String.valueOf(parentPos.z())))
                .build();
        plugin.getPluginConfig().sounds().linkBind().play(player);
        plugin.getMessageService().send(player, "linked.bound", placeholders);
    }

    private static boolean matchesTrigger(Action action, boolean sneaking, MainConfig.BindTrigger trigger) {
        if (trigger == null || trigger == MainConfig.BindTrigger.NONE) {
            return false;
        }
        boolean isLeft = action == Action.LEFT_CLICK_BLOCK || action == Action.LEFT_CLICK_AIR;
        boolean isRight = action == Action.RIGHT_CLICK_BLOCK || action == Action.RIGHT_CLICK_AIR;
        return switch (trigger) {
            case LEFT_CLICK -> !sneaking && action == Action.LEFT_CLICK_BLOCK;
            case RIGHT_CLICK -> !sneaking && action == Action.RIGHT_CLICK_BLOCK;
            case SNEAK_LEFT_CLICK -> sneaking && isLeft;
            case SNEAK_RIGHT_CLICK -> sneaking && isRight;
            case NONE -> false;
        };
    }
}
