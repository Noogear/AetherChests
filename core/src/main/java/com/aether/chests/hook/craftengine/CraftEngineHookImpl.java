package com.aether.chests.hook.craftengine;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.hook.ChestCarrierBridge;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.item.BukkitItemDefinition;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import net.momirealms.craftengine.bukkit.util.LocationUtils;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.BlockDefinition;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.item.behavior.BlockItem;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.util.Direction;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.core.world.CEWorld;
import net.momirealms.craftengine.core.world.chunk.CEChunk;
import net.momirealms.craftengine.libraries.antigrieflib.Flag;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Slim {@link ChestCarrierBridge} implementation active when CraftEngine is enabled.
 */
public final class CraftEngineHookImpl implements ChestCarrierBridge {

    private static volatile @Nullable AetherChestsPlugin pluginRef;

    private final AetherChestsPlugin plugin;
    private final CraftEngineListener listener;

    public CraftEngineHookImpl(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        pluginRef = plugin;
        this.listener = new CraftEngineListener(plugin, this);
    }

    public static @Nullable AetherChestsPlugin getPlugin() {
        return pluginRef;
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public boolean isReadyForValidation() {
        try {
            CraftEngine instance = CraftEngine.instance();
            return instance.isFullyLoaded() && !instance.isReloading();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isCustomChestBlock(@Nullable Block block) {
        if (block == null) {
            return false;
        }
        ImmutableBlockState state = CraftEngineBlocks.getCustomBlockState(block);
        return state != null && !state.isEmpty() && state.behavior().getFirst(AetherChestBlockBehavior.class) != null;
    }

    @Override
    public boolean isCustomBlockItem(@Nullable ItemStack itemStack) {
        if (itemStack == null || itemStack.getType().isAir()) {
            return false;
        }
        BukkitItemDefinition definition = CraftEngineItems.byItemStack(itemStack);
        return definition != null && definition.behavior().getFirst(BlockItem.class) != null;
    }

    @Override
    public void syncOpenState(AbstractAetherChest chest, boolean open) {
        Location loc = chest.getPosition().toLocation();
        if (loc != null) {
            withController(loc, controller -> controller.updateOpenBlockState(open));
        }
    }

    @Override
    public void playOpenSound(Location location) {
        withController(location, AetherChestBlockController::playOpenSound);
    }

    @Override
    public void playCloseSound(Location location) {
        withController(location, AetherChestBlockController::playCloseSound);
    }

    @Override
    public @Nullable ItemStack createCustomItem(ChestProfile profile, int amount) {
        String ceItemId = profile.carrier().craftEngineItemId();
        if (ceItemId == null || ceItemId.isBlank()) {
            return null;
        }
        BukkitItemDefinition definition = CraftEngineItems.byId(ceItemId);
        if (definition == null) {
            return null;
        }
        ItemStack stack = definition.buildBukkitItem();
        return stack == null ? null : profile.tagItemStack(stack, amount);
    }

    @Override
    public boolean placeCustomChestBlock(Location location, String blockId, float playerYaw) {
        if (location == null || location.getWorld() == null || blockId == null || blockId.isBlank()) {
            return false;
        }
        try {
            BlockDefinition definition = CraftEngineBlocks.byId(Key.of(blockId));
            if (definition == null) {
                return false;
            }
            ImmutableBlockState state = definition.defaultState();
            AetherChestBlockBehavior behavior = state.behavior().getFirst(AetherChestBlockBehavior.class);
            if (behavior != null) {
                if (behavior.facingProperty != null) {
                    state = state.with(behavior.facingProperty, Direction.fromYaw(playerYaw).opposite());
                }
                if (behavior.openProperty != null) {
                    state = state.with(behavior.openProperty, false);
                }
            }
            return CraftEngineBlocks.place(location, state, false);
        } catch (Throwable ex) {
            plugin.getLogger().warning("Failed to place CraftEngine chest block '" + blockId + "': " + ex.getMessage());
            return false;
        }
    }

    @Override
    public boolean removeCustomBlock(Location location) {
        if (location == null || location.getWorld() == null) {
            return false;
        }
        Block block = location.getBlock();
        withController(location, controller -> {
            controller.markHandledByCustomBreakEvent();
            controller.setBoundChest(null);
        });
        return CraftEngineBlocks.remove(block);
    }

    @Override
    public void bindCustomChest(Location location, AbstractAetherChest chest) {
        if (location != null && location.getWorld() != null && chest != null) {
            withController(location, controller -> controller.setBoundChest(chest));
        }
    }

    @Override
    public void onAetherChestsEnable() {
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        syncActiveControllers();
    }

    @Override
    public void onAetherChestsDisable() {
        pluginRef = null;
    }

    @Override
    public void onProfileConfigReload() {
        syncActiveControllers();
    }

    @Override
    public void syncTickerState(AbstractAetherChest chest) {
        Location loc = chest.getPosition().toLocation();
        if (loc != null && loc.isChunkLoaded()) {
            withController(loc, AetherChestBlockController::syncTickerState);
        }
    }

    @Override
    public boolean hasAntiGriefProviders() {
        try {
            return BukkitCraftEngine.instance().antiGriefProvider().providers().length > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean testAntiGriefOpenContainer(Player player, Location location) {
        return testAntiGrief(player, Flag.OPEN_CONTAINER, location);
    }

    @Override
    public boolean testAntiGriefPlace(Player player, Location location) {
        return testAntiGrief(player, Flag.PLACE, location);
    }

    @Override
    public boolean testAntiGriefBreak(Player player, Location location) {
        return testAntiGrief(player, Flag.BREAK, location);
    }

    private static boolean testAntiGrief(@Nullable Player player, Flag<Location> flag, @Nullable Location location) {
        if (player == null || location == null || location.getWorld() == null) {
            return false;
        }
        try {
            return BukkitCraftEngine.instance().antiGriefProvider().test(player, flag, location);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Refreshes behavior references and binds chest controllers across already-loaded chunks.
     */
    public void syncActiveControllers() {
        for (World world : Bukkit.getWorlds()) {
            CEWorld ceWorld = BukkitAdaptor.adapt(world).storageWorld();
            if (ceWorld == null) {
                continue;
            }
            for (Chunk chunk : world.getLoadedChunks()) {
                CEChunk ceChunk = ceWorld.getChunkAtIfLoaded(chunk.getX(), chunk.getZ());
                if (ceChunk == null || ceChunk.blockEntities().isEmpty()) {
                    continue;
                }
                Location anchor = chunk.getBlock(0, world.getMinHeight(), 0).getLocation();
                Bukkit.getRegionScheduler().execute(plugin, anchor, () -> {
                    for (BlockEntity be : ceChunk.blockEntities()) {
                        ImmutableBlockState state = be.blockState();
                        AetherChestBlockBehavior activeBehavior = state != null
                                ? state.behavior().getFirst(AetherChestBlockBehavior.class)
                                : null;
                        be.controller.let(AetherChestBlockController.class, controller -> {
                            if (activeBehavior != null) {
                                controller.setBehavior(activeBehavior);
                            }
                            AbstractAetherChest chest = controller.ensureChest(null, null);
                            if (chest != null) {
                                chest.startTickTaskIfNeeded();
                            }
                        });
                    }
                });
            }
        }
    }

    private static void withController(Location loc, Consumer<AetherChestBlockController> consumer) {
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        CEWorld ceWorld = BukkitAdaptor.adapt(world).storageWorld();
        if (ceWorld == null) {
            return;
        }
        BlockEntity be = ceWorld.getBlockEntityAtIfLoaded(LocationUtils.toBlockPos(loc));
        if (be == null) {
            return;
        }
        ImmutableBlockState state = be.blockState();
        AetherChestBlockBehavior behavior = state != null && !state.isEmpty()
                ? state.behavior().getFirst(AetherChestBlockBehavior.class)
                : null;
        if (behavior != null) {
            be.controller.let(AetherChestBlockController.class, behavior.controllerId(), consumer);
        }
    }
}
