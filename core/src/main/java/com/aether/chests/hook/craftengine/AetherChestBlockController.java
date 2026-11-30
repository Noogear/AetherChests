package com.aether.chests.hook.craftengine;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.UpdateFlags;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.block.entity.BlockEntityController;
import net.momirealms.craftengine.core.block.property.Property;
import net.momirealms.craftengine.core.sound.SoundData;
import net.momirealms.craftengine.core.world.Vec3d;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * CraftEngine {@link BlockEntityController} managing open/close states, carrier sounds,
 * shared {@link AetherWorldlyContainer} hopper access, and unload/break cleanup while
 * delegating ticking to the unified chunk-merged {@code AetherChunkTicker}.
 */
public final class AetherChestBlockController extends BlockEntityController {

    private volatile AetherChestBlockBehavior behavior;
    private volatile @Nullable AbstractAetherChest boundChest;
    private volatile @Nullable Object worldlyContainer;
    private volatile boolean handledByCustomBreakEvent = false;

    public AetherChestBlockController(BlockEntity blockEntity, AetherChestBlockBehavior behavior) {
        super(blockEntity);
        this.behavior = behavior;
    }

    public void setBehavior(AetherChestBlockBehavior updatedBehavior) {
        if (updatedBehavior != null) {
            this.behavior = updatedBehavior;
        }
    }

    public @Nullable AbstractAetherChest getBoundChest() {
        return boundChest;
    }

    public void setBoundChest(@Nullable AbstractAetherChest chest) {
        this.boundChest = chest;
        this.worldlyContainer = null;
        if (chest != null) {
            chest.setCustomCarrier(true);
        }
        syncTickerState();
    }

    public void syncTickerState() {
        AbstractAetherChest chest = this.boundChest;
        if (chest != null) {
            chest.startTickTaskIfNeeded();
        }
    }

    public void markHandledByCustomBreakEvent() {
        this.handledByCustomBreakEvent = true;
    }

    public @Nullable AbstractAetherChest ensureChest(@Nullable UUID fallbackPlacer, @Nullable String fallbackPlacerName) {
        AbstractAetherChest current = this.boundChest;
        if (current != null && !current.isRemoved()) {
            return current;
        }
        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        Location loc = toBukkitLocation();
        if (plugin == null || loc == null) {
            return null;
        }

        ChestProfile profile = behavior.resolveProfile(plugin);
        if (profile == null) {
            return null;
        }

        UUID placer = fallbackPlacer != null ? fallbackPlacer : AbstractAetherChest.UNKNOWN_PLACER;
        AbstractAetherChest chest = plugin.getChestManager().ensureCraftEngineChest(
                placer,
                fallbackPlacerName,
                loc,
                profile,
                false
        );
        setBoundChest(chest);
        return chest;
    }

    public @Nullable Object getOrCreateWorldlyContainer() {
        AbstractAetherChest chest = ensureChest(null, null);
        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        if (chest == null || plugin == null) {
            return null;
        }
        Object container = this.worldlyContainer;
        if (container == null) {
            container = plugin.getNmsBridge().createWorldlyContainer(
                    chest,
                    () -> super.blockEntity.world.blockEntityChanged(super.blockEntity.pos),
                    () -> super.blockEntity.isValid()
            );
            this.worldlyContainer = container;
        }
        return container;
    }

    @Override
    public void onLoad() {
        AbstractAetherChest chest = ensureChest(null, null);
        if (chest != null) {
            chest.startTickTaskIfNeeded();
            if (!chest.hasActiveNonSpectatorViewers()) {
                updateOpenBlockState(false);
            }
        }
    }

    @Override
    public void onUnload() {
        AbstractAetherChest chest = this.boundChest;
        if (chest != null) {
            chest.cancelTickTask();
            chest.forceCloseCarrierState();
        }
        this.worldlyContainer = null;
    }

    @Override
    public void onRemove() {
        if (this.handledByCustomBreakEvent) {
            this.boundChest = null;
            this.worldlyContainer = null;
            return;
        }
        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        AbstractAetherChest chest = this.boundChest;
        if (chest == null && plugin != null) {
            Location loc = toBukkitLocation();
            if (loc != null) {
                chest = plugin.getChestManager().getChest(loc);
            }
        }
        if (chest != null && !chest.isRemoved()) {
            chest.onBreak(null, null);
            if (plugin != null) {
                plugin.getChestManager().removeChest(chest);
            }
        }
        this.boundChest = null;
        this.worldlyContainer = null;
    }

    public void updateOpenBlockState(boolean open) {
        if (this.behavior.openProperty == null) {
            return;
        }
        ImmutableBlockState state = super.blockEntity.world.getBlockStateAtIfLoaded(super.blockEntity.pos);
        if (state == null || !super.blockEntity.isValidBlockState(state)) {
            return;
        }
        Property<Boolean> property = state.getProperty("open");
        if (property == null) {
            return;
        }
        Boolean current = state.getNullable(property);
        if (current != null && current == open) {
            return;
        }
        super.blockEntity.world.world().setBlockState(
                super.blockEntity.pos.x(),
                super.blockEntity.pos.y(),
                super.blockEntity.pos.z(),
                state.with(property, open),
                UpdateFlags.UPDATE_ALL
        );
    }

    public void playOpenSound() {
        playSound(this.behavior.openSound);
    }

    public void playCloseSound() {
        playSound(this.behavior.closeSound);
    }

    private void playSound(@Nullable SoundData soundData) {
        if (soundData != null) {
            super.blockEntity.world.world().playBlockSound(Vec3d.atCenterOf(super.blockEntity.pos), soundData);
        }
    }

    private @Nullable Location toBukkitLocation() {
        org.bukkit.World bukkitWorld = Bukkit.getWorld(super.blockEntity.world.uuid());
        return bukkitWorld == null ? null : new Location(
                bukkitWorld,
                super.blockEntity.pos.x(),
                super.blockEntity.pos.y(),
                super.blockEntity.pos.z()
        );
    }
}
