package com.aether.chests.listener;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.ChestManager;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.runtime.spatial.BlockPos;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.BlockType;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Handles custom chest placement (supporting separate handheld vs placed block materials), breaking, and explosions.
 */
public final class BlockListener implements Listener {

    private static final BlockFace[] HORIZONTAL_FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };
    private static final BlockFace[] ALL_SIX_FACES = {
            BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    private final AetherChestsPlugin plugin;
    private final ThreadLocal<Boolean> placingSynthetically = ThreadLocal.withInitial(() -> false);

    public BlockListener(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public static boolean hasDoubleChestNeighbor(Block center) {
        for (BlockFace face : HORIZONTAL_FACES) {
            if (ItemUtil.isDoubleChestMaterial(center.getRelative(face).getType())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasSpecialChestNeighbor(AetherChestsPlugin plugin, Block center) {
        for (BlockFace face : ALL_SIX_FACES) {
            Block relative = center.getRelative(face);
            if (plugin.getChestManager().hasChestAt(relative.getLocation())) {
                return true;
            }
        }
        return false;
    }

    public static void notifyAdjacentSpecialChestBlocked(AetherChestsPlugin plugin, Player player) {
        plugin.getMessageService().send(player, "chest.adjacent-special-chest-blocked");
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChestPlaceAdjacentCheck(BlockPlaceEvent event) {
        if (placingSynthetically.get()) {
            return;
        }
        Block placed = event.getBlockPlaced();
        ChestProfile profile = plugin.getChestManager().resolveProfileFromItem(event.getItemInHand());
        if (profile != null
                && !plugin.getPluginConfig().settings().allowAdjacentSpecialChests()
                && hasSpecialChestNeighbor(plugin, placed)) {
            event.setCancelled(true);
            notifyAdjacentSpecialChestBlocked(plugin, event.getPlayer());
            return;
        }

        Material effectivePlacedType = placed.getType();
        if (profile != null) {
            AbstractAetherChest parent = null;
            if (profile.chestType() == ChestType.LINKED_CHEST && !profile.carrier().overrideParentBlock()) {
                BlockPos parentPos = plugin.getChestManager().resolveLinkedParentFromItem(event.getItemInHand());
                if (parentPos != null) {
                    parent = plugin.getChestManager().acquireSharedParent(parentPos);
                }
            }
            ChestManager.ResolvedBlockAppearance appearance =
                    plugin.getChestManager().resolvePlacementBlockAppearance(profile, parent);
            if (appearance.isCustomBlock() && plugin.getCarrierBridge().isAvailable()) {
                return;
            }
            effectivePlacedType = appearance.vanillaMaterial();
        }

        if (!ItemUtil.isDoubleChestMaterial(effectivePlacedType)) {
            return;
        }

        for (BlockFace face : HORIZONTAL_FACES) {
            Block neighbor = placed.getRelative(face);
            if (!ItemUtil.isDoubleChestMaterial(neighbor.getType())) {
                continue;
            }
            if (profile != null || plugin.getChestManager().getChest(neighbor.getLocation()) != null) {
                event.setCancelled(true);
                plugin.getMessageService().send(event.getPlayer(), "chest.double-chest-blocked");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChestPlace(BlockPlaceEvent event) {
        if (placingSynthetically.get()) {
            return;
        }
        if (!event.canBuild()) {
            event.setCancelled(true);
            return;
        }
        Block placed = event.getBlockPlaced();
        if (plugin.getCarrierBridge().isCustomChestBlock(placed)) {
            return;
        }

        ChestProfile profile = plugin.getChestManager().resolveProfileFromItem(event.getItemInHand());
        if (profile == null) {
            return;
        }

        Player player = event.getPlayer();
        if (!plugin.getChestManager().validateChestPlacement(player, placed.getLocation(), profile)) {
            event.setCancelled(true);
            return;
        }
        if (profile.chestType() == ChestType.LINKED_CHEST) {
            BlockPos parentPos = plugin.getChestManager().resolveLinkedParentFromItem(event.getItemInHand());
            if (parentPos == null) {
                event.setCancelled(true);
                plugin.getMessageService().send(player, "linked.unbound");
                return;
            }
            BlockPos placedPos = BlockPos.of(placed.getLocation());
            AbstractAetherChest parent = placedPos.equals(parentPos)
                    ? null
                    : plugin.getChestManager().acquireSharedParent(parentPos);
            if (!plugin.getChestManager().validateLinkedChestPlacement(player, placed.getLocation(), parent)) {
                event.setCancelled(true);
                return;
            }
            plugin.getChestManager().createAndPlaceLinkedChest(
                    player.getUniqueId(),
                    player.getName(),
                    placed.getLocation(),
                    profile,
                    parentPos,
                    parent,
                    player.getLocation().getYaw(),
                    player.getLocation().getPitch(),
                    false
            );
        } else {
            AbstractAetherChest created = plugin.getChestManager().createAndPlaceChest(
                    player.getUniqueId(),
                    player.getName(),
                    placed.getLocation(),
                    profile,
                    player.getLocation().getYaw(),
                    player.getLocation().getPitch(),
                    false
            );
            plugin.getChestManager().restoreContentsFromItem(created, event.getItemInHand());
        }
        var placeSound = plugin.getPluginConfig().sounds().chestPlace();
        if (!placeSound.isSilent()) {
            placeSound.playAt(placed.getWorld(), placed.getLocation().add(0.5, 0.5, 0.5));
        }
        plugin.getMessageService().send(
                player,
                "chest.placed",
                Placeholder.component("name", profile.displayName())
        );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onNonBlockChestInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_BLOCK && action != Action.RIGHT_CLICK_AIR) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand == null || event.useItemInHand() == Event.Result.DENY) {
            return;
        }

        Player player = event.getPlayer();
        ItemStack handItem = player.getInventory().getItem(hand);
        ChestProfile profile = plugin.getChestManager().resolveProfileFromItem(handItem);
        if (profile == null) {
            return;
        }

        // Standard placeable blocks and CraftEngine block items route through BlockPlaceEvent / CustomBlockPlaceEvent.
        if (plugin.getCarrierBridge().isCustomBlockItem(handItem) || handItem.getType().asBlockType() != null) {
            return;
        }

        if (action == Action.RIGHT_CLICK_AIR) {
            // Prevent consumable/projectile vanilla items (e.g., ENDER_EYE, ENDER_PEARL) from triggering in mid-air.
            event.setCancelled(true);
            return;
        }

        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        BlockType clickedType = clicked.getType().asBlockType();
        if (((clickedType != null && clickedType.isInteractable()) || plugin.getCarrierBridge().isCustomChestBlock(clicked))
                && !player.isSneaking()) {
            return;
        }

        event.setCancelled(true);

        BlockPos parentPos = null;
        AbstractAetherChest parent = null;
        if (profile.chestType() == ChestType.LINKED_CHEST) {
            parentPos = plugin.getChestManager().resolveLinkedParentFromItem(handItem);
            if (parentPos == null) {
                plugin.getMessageService().send(player, "linked.unbound");
                return;
            }
        }

        Block targetBlock = clicked.isReplaceable() ? clicked : clicked.getRelative(event.getBlockFace());
        World world = targetBlock.getWorld();
        if (targetBlock.getY() < world.getMinHeight() || targetBlock.getY() >= world.getMaxHeight()) {
            return;
        }
        if (!targetBlock.isEmpty() && !targetBlock.isReplaceable()) {
            return;
        }
        if (targetBlock.getType() == Material.BEDROCK) {
            return;
        }

        if (!plugin.getChestManager().validateChestPlacement(player, targetBlock.getLocation(), profile)) {
            return;
        }

        if (profile.chestType() == ChestType.LINKED_CHEST) {
            BlockPos targetPos = BlockPos.of(targetBlock.getLocation());
            parent = targetPos.equals(parentPos)
                    ? null
                    : plugin.getChestManager().acquireSharedParent(parentPos);
            if (!plugin.getChestManager().validateLinkedChestPlacement(player, targetBlock.getLocation(), parent)) {
                return;
            }
        }

        ChestManager.ResolvedBlockAppearance appearance =
                plugin.getChestManager().resolvePlacementBlockAppearance(profile, parent);
        boolean useCustomBlock = appearance.isCustomBlock() && plugin.getCarrierBridge().isAvailable();

        if (!plugin.getPluginConfig().settings().allowAdjacentSpecialChests()
                && hasSpecialChestNeighbor(plugin, targetBlock)) {
            notifyAdjacentSpecialChestBlocked(plugin, player);
            return;
        }

        if (!useCustomBlock && ItemUtil.isDoubleChestMaterial(appearance.vanillaMaterial())
                && hasDoubleChestNeighbor(targetBlock)) {
            plugin.getMessageService().send(player, "chest.double-chest-blocked");
            return;
        }

        BoundingBox box = BoundingBox.of(targetBlock);
        if (!world.getNearbyEntities(box, e -> e instanceof LivingEntity).isEmpty()) {
            return;
        }

        Location targetLoc = targetBlock.getLocation();
        if (!plugin.getProtectionService().canPlace(player, targetBlock, targetLoc)) {
            plugin.getMessageService().send(player, "chest.protection-no-permission");
            return;
        }

        float yaw = player.getLocation().getYaw();
        float pitch = player.getLocation().getPitch();
        BlockState oldState = targetBlock.getState();

        placingSynthetically.set(Boolean.TRUE);
        try {
            if (useCustomBlock) {
                if (!plugin.getCarrierBridge().placeCustomChestBlock(targetLoc, appearance.craftEngineBlockId(), yaw)) {
                    return;
                }
            } else {
                ChestManager.applyVanillaContainerBlock(targetBlock, appearance.vanillaMaterial(), yaw, pitch);
            }

            BlockPlaceEvent synthetic = new BlockPlaceEvent(
                    targetBlock,
                    oldState,
                    clicked,
                    handItem,
                    player,
                    true,
                    hand
            );
            Bukkit.getPluginManager().callEvent(synthetic);
            if (synthetic.isCancelled() || !synthetic.canBuild()) {
                if (useCustomBlock) {
                    plugin.getCarrierBridge().removeCustomBlock(targetLoc);
                }
                oldState.update(true, false);
                return;
            }
        } finally {
            placingSynthetically.set(Boolean.FALSE);
        }

        if (player.getGameMode() != GameMode.CREATIVE) {
            if (handItem.getAmount() <= 1) {
                player.getInventory().setItem(hand, ItemStack.empty());
            } else {
                handItem.setAmount(handItem.getAmount() - 1);
            }
        }

        if (!useCustomBlock) {
            world.playSound(
                    targetLoc.clone().add(0.5, 0.5, 0.5),
                    targetBlock.getBlockData().getSoundGroup().getPlaceSound(),
                    SoundCategory.BLOCKS,
                    1.0f,
                    0.8f
            );
        }

        if (profile.chestType() == ChestType.LINKED_CHEST) {
            plugin.getChestManager().createAndPlaceLinkedChest(
                    player.getUniqueId(),
                    player.getName(),
                    targetLoc,
                    profile,
                    parentPos,
                    parent,
                    yaw,
                    pitch,
                    true
            );
        } else {
            AbstractAetherChest created = plugin.getChestManager().createAndPlaceChest(
                    player.getUniqueId(),
                    player.getName(),
                    targetLoc,
                    profile,
                    yaw,
                    pitch,
                    true
            );
            plugin.getChestManager().restoreContentsFromItem(created, handItem);
        }
        var placeSound = plugin.getPluginConfig().sounds().chestPlace();
        if (!placeSound.isSilent()) {
            placeSound.playAt(world, targetLoc.clone().add(0.5, 0.5, 0.5));
        }

        plugin.getMessageService().send(
                player,
                "chest.placed",
                Placeholder.component("name", profile.displayName())
        );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChestBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (plugin.getCarrierBridge().isCustomChestBlock(block)) {
            return;
        }
        AbstractAetherChest chest = plugin.getChestManager().getChest(block.getLocation());
        if (chest == null) {
            return;
        }

        event.setCancelled(true);
        Player player = event.getPlayer();
        if (chest instanceof StorageUnitChest storage
                && !storage.isNativeEmpty()
                && plugin.getPluginConfig().settings().requireSneakBreakNonEmptyStorage()
                && !player.isSneaking()
                && !player.hasPermission("aetherchests.bypass.break-protect")) {
            plugin.getMessageService().send(player, "storage.sneak-to-break");
            return;
        }
        ChestProfile profile = chest.getProfile();

        if (player.getGameMode() != GameMode.CREATIVE) {
            ItemStack droppedChest = chest instanceof LinkedAetherChest
                    ? plugin.getChestManager().createUnboundLinkedChestItem(profile, 1)
                    : plugin.getChestManager().createChestItem(profile, 1);
            plugin.getChestManager().embedContentsOnBreak(chest, droppedChest);
            boolean autoCollect = profile.interaction().autoCollect();
            ItemUtil.dropOrCollect(
                    player,
                    List.of(droppedChest),
                    autoCollect,
                    chest.getLocation(),
                    plugin.getStackerProvider()
            );
        }

        chest.onBreak(player, event);
        plugin.getChestManager().removeChest(chest);
        block.setType(Material.AIR);

        var breakSound = plugin.getPluginConfig().sounds().chestBreak();
        if (!breakSound.isSilent()) {
            breakSound.playAt(block.getWorld(), block.getLocation().add(0.5, 0.5, 0.5));
        }
        plugin.getMessageService().send(
                player,
                "chest.broken",
                Placeholder.component("name", profile.displayName())
        );
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (event.blockList().isEmpty()) {
            return;
        }
        EntityType type = event.getEntityType();
        if (type == EntityType.WIND_CHARGE || type == EntityType.BREEZE_WIND_CHARGE) {
            return;
        }
        handleExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (event.blockList().isEmpty()) {
            return;
        }
        handleExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        if (event.getTo() == block.getType() || plugin.getCarrierBridge().isCustomChestBlock(block)) {
            return;
        }
        AbstractAetherChest chest = plugin.getChestManager().getChest(block.getLocation());
        if (chest == null) {
            return;
        }
        if (plugin.getPluginConfig().settings().entityChangeProof()) {
            event.setCancelled(true);
            return;
        }
        destroyChestByEnvironment(chest, block, 100);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        Block block = event.getBlock();
        if (!ItemUtil.isContainerMaterial(block.getType())) {
            return;
        }
        AbstractAetherChest chest = plugin.getChestManager().getChest(block.getLocation());
        if (chest == null) {
            return;
        }
        if (plugin.getPluginConfig().settings().fireProof()) {
            event.setCancelled(true);
        } else {
            destroyChestByEnvironment(chest, block, 100);
        }
    }

    private void handleExplosionBlocks(List<Block> blockList) {
        var settings = plugin.getPluginConfig().settings();
        boolean explodeProof = settings.explodeProof();
        int dropChance = settings.explodeDropChance();

        for (Block block : List.copyOf(blockList)) {
            if (!ItemUtil.isContainerMaterial(block.getType()) || plugin.getCarrierBridge().isCustomChestBlock(block)) {
                continue;
            }
            AbstractAetherChest chest = plugin.getChestManager().getChest(block.getLocation());
            if (chest == null) {
                continue;
            }

            blockList.remove(block);
            if (explodeProof) {
                continue;
            }
            destroyChestByEnvironment(chest, block, dropChance);
            block.setType(Material.AIR);
        }
    }

    private void destroyChestByEnvironment(AbstractAetherChest chest, Block block, int dropChance) {
        ChestProfile profile = chest.getProfile();
        if (dropChance > 0 && (dropChance == 100 || ThreadLocalRandom.current().nextInt(100) < dropChance)) {
            ItemStack droppedChest = chest instanceof LinkedAetherChest
                    ? plugin.getChestManager().createUnboundLinkedChestItem(profile, 1)
                    : plugin.getChestManager().createChestItem(profile, 1);
            ItemUtil.dropOrCollect(
                    null,
                    List.of(droppedChest),
                    false,
                    block.getLocation(),
                    plugin.getStackerProvider()
            );
        }
        chest.onBreak(null, null);
        plugin.getChestManager().removeChest(chest);
    }
}
