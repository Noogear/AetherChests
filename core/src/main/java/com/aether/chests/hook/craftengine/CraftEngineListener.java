package com.aether.chests.hook.craftengine;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.ChestManager;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.listener.BlockListener;
import com.aether.chests.util.BlockPosKey;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent;
import net.momirealms.craftengine.bukkit.api.event.CustomBlockBreakEvent;
import net.momirealms.craftengine.bukkit.api.event.CustomBlockPlaceEvent;
import net.momirealms.craftengine.bukkit.util.LocationUtils;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import net.momirealms.craftengine.core.world.CEWorld;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * Bridges CraftEngine custom block place, break, and reload events with {@link AetherChestsPlugin}.
 */
public final class CraftEngineListener implements Listener {

    private final AetherChestsPlugin plugin;
    private final CraftEngineHookImpl hook;

    public CraftEngineListener(AetherChestsPlugin plugin, CraftEngineHookImpl hook) {
        this.plugin = plugin;
        this.hook = hook;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCustomBlockPlace(CustomBlockPlaceEvent event) {
        ImmutableBlockState state = event.blockState();
        AetherChestBlockBehavior behavior = state.behavior().getFirst(AetherChestBlockBehavior.class);
        if (behavior == null) {
            return;
        }

        Player player = event.player();
        ItemStack handItem = event.hand() == InteractionHand.MAIN_HAND
                ? player.getInventory().getItemInMainHand()
                : player.getInventory().getItemInOffHand();
        ChestProfile itemProfile = plugin.getChestManager().resolveProfileFromItem(handItem);
        Location loc = event.location();

        if (!plugin.getPluginConfig().settings().allowAdjacentSpecialChests()
                && BlockListener.hasSpecialChestNeighbor(plugin, loc.getBlock())) {
            event.setCancelled(true);
            BlockListener.notifyAdjacentSpecialChestBlocked(plugin, player);
            return;
        }

        if (itemProfile != null && itemProfile.chestType() == ChestType.LINKED_CHEST) {
            BlockPosKey parentPos = plugin.getChestManager().resolveLinkedParentFromItem(handItem);
            if (parentPos == null) {
                event.setCancelled(true);
                plugin.getMessageService().send(player, "linked.unbound");
                return;
            }
            BlockPosKey placedPos = BlockPosKey.of(loc);
            AbstractAetherChest parent = placedPos.equals(parentPos)
                    ? null
                    : plugin.getChestManager().acquireSharedParent(parentPos);
            if (!plugin.getChestManager().validateLinkedChestPlacement(player, parent)) {
                event.setCancelled(true);
                return;
            }

            ChestManager.ResolvedBlockAppearance appearance =
                    plugin.getChestManager().resolvePlacementBlockAppearance(itemProfile, parent);
            if (appearance.isCustomBlock() && appearance.craftEngineBlockId().equalsIgnoreCase(behavior.blockId())) {
                AbstractAetherChest chest = plugin.getChestManager().createAndPlaceLinkedCustomChest(
                        player.getUniqueId(),
                        player.getName(),
                        loc,
                        itemProfile,
                        parentPos,
                        parent
                );
                bindController(loc, behavior.controllerId(), chest);
                chest.startTickTaskIfNeeded();
            } else {
                if (!appearance.isCustomBlock() && ItemUtil.isDoubleChestMaterial(appearance.vanillaMaterial())
                        && BlockListener.hasDoubleChestNeighbor(loc.getBlock())) {
                    event.setCancelled(true);
                    plugin.getMessageService().send(player, "chest.double-chest-blocked");
                    return;
                }
                CraftEngineBlocks.remove(loc.getBlock(), false);
                plugin.getChestManager().createAndPlaceLinkedChest(
                        player.getUniqueId(),
                        player.getName(),
                        loc,
                        itemProfile,
                        parentPos,
                        parent,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch(),
                        false
                );
            }
            plugin.getMessageService().send(
                    player,
                    "chest.placed",
                    Placeholder.component("name", itemProfile.displayName())
            );
            return;
        }

        if (itemProfile != null) {
            ChestManager.ResolvedBlockAppearance appearance =
                    plugin.getChestManager().resolvePlacementBlockAppearance(itemProfile, null);
            if (!appearance.isCustomBlock() || !appearance.craftEngineBlockId().equalsIgnoreCase(behavior.blockId())) {
                if (!appearance.isCustomBlock() && ItemUtil.isDoubleChestMaterial(appearance.vanillaMaterial())
                        && BlockListener.hasDoubleChestNeighbor(loc.getBlock())) {
                    event.setCancelled(true);
                    plugin.getMessageService().send(player, "chest.double-chest-blocked");
                    return;
                }
                CraftEngineBlocks.remove(loc.getBlock(), false);
                plugin.getChestManager().createAndPlaceChest(
                        player.getUniqueId(),
                        player.getName(),
                        loc,
                        itemProfile,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch(),
                        false
                );
                plugin.getMessageService().send(
                        player,
                        "chest.placed",
                        Placeholder.component("name", itemProfile.displayName())
                );
                return;
            }
        }

        ChestProfile profile = itemProfile != null ? itemProfile : behavior.resolveProfile(plugin);
        if (profile == null) {
            plugin.getLogger().warning("No profile configured in chests/*.yml for CraftEngine chest block '" + behavior.blockId() + "'.");
            return;
        }

        AbstractAetherChest chest = plugin.getChestManager().ensureCraftEngineChest(
                player.getUniqueId(),
                player.getName(),
                loc,
                profile,
                itemProfile != null
        );
        if (chest == null) {
            return;
        }
        bindController(loc, behavior.controllerId(), chest);
        chest.startTickTaskIfNeeded();

        if (itemProfile != null) {
            plugin.getMessageService().send(
                    player,
                    "chest.placed",
                    Placeholder.component("name", profile.displayName())
            );
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCustomBlockBreak(CustomBlockBreakEvent event) {
        ImmutableBlockState state = event.blockState();
        AetherChestBlockBehavior behavior = state.behavior().getFirst(AetherChestBlockBehavior.class);
        if (behavior == null) {
            return;
        }

        Location loc = event.location();
        Player bukkitPlayer = event.player().platformPlayer();
        if (bukkitPlayer != null && !plugin.getProtectionService().canBreakBlock(
                bukkitPlayer,
                event.bukkitBlock() != null ? event.bukkitBlock() : loc.getBlock()
        )) {
            event.setCancelled(true);
            return;
        }

        CEWorld ceWorld = BukkitAdaptor.adapt(loc.getWorld()).storageWorld();
        if (ceWorld != null) {
            BlockEntity be = ceWorld.getBlockEntityAtIfLoaded(LocationUtils.toBlockPos(loc));
            if (be != null) {
                be.controller.let(
                        AetherChestBlockController.class,
                        behavior.controllerId(),
                        AetherChestBlockController::markHandledByCustomBreakEvent
                );
            }
        }

        AbstractAetherChest chest = plugin.getChestManager().getChest(loc);
        if (chest != null) {
            ChestProfile profile = chest.getProfile();
            event.setDropItems(false);
            if (bukkitPlayer == null || bukkitPlayer.getGameMode() != GameMode.CREATIVE) {
                ItemStack drop = chest instanceof LinkedAetherChest
                        ? plugin.getChestManager().createUnboundLinkedChestItem(profile, 1)
                        : plugin.getChestManager().createChestItem(profile, 1);
                boolean autoCollect = !(chest instanceof LinkedAetherChest) && profile.interaction().autoCollect();
                ItemUtil.dropOrCollect(
                        bukkitPlayer,
                        List.of(drop),
                        autoCollect,
                        loc,
                        plugin.getStackerProvider()
                );
            }
            chest.onBreak(bukkitPlayer, null);
            plugin.getChestManager().removeChest(chest);

            if (bukkitPlayer != null) {
                plugin.getMessageService().send(
                        bukkitPlayer,
                        "chest.broken",
                        Placeholder.component("name", profile.displayName())
                );
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCraftEngineReload(CraftEngineReloadEvent event) {
        hook.syncActiveControllers();
    }

    private static void bindController(Location loc, int controllerId, AbstractAetherChest chest) {
        if (loc.getWorld() == null) {
            return;
        }
        CEWorld ceWorld = BukkitAdaptor.adapt(loc.getWorld()).storageWorld();
        if (ceWorld == null) {
            return;
        }
        BlockEntity be = ceWorld.getBlockEntityAtIfLoaded(LocationUtils.toBlockPos(loc));
        if (be != null) {
            AetherChestBlockController controller = be.controller.getAt(AetherChestBlockController.class, controllerId);
            if (controller != null) {
                controller.setBoundChest(chest);
            }
        }
    }
}
