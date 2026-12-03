package com.aether.chests.hook.craftengine;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.platform.NativeBlockRef;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.block.behavior.BukkitBlockBehavior;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import net.momirealms.craftengine.core.block.BlockDefinition;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.behavior.BlockBehaviorFactory;
import net.momirealms.craftengine.core.block.behavior.EntityBlock;
import net.momirealms.craftengine.core.block.behavior.WorldlyContainerHolder;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.block.entity.BlockEntityController;
import net.momirealms.craftengine.core.block.property.Property;
import net.momirealms.craftengine.core.entity.player.InteractionResult;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.sound.SoundData;
import net.momirealms.craftengine.core.util.Direction;
import net.momirealms.craftengine.core.world.BlockPos;
import net.momirealms.craftengine.core.world.CEWorld;
import net.momirealms.craftengine.core.world.context.BlockPlaceContext;
import net.momirealms.craftengine.core.world.context.UseOnContext;
import net.momirealms.craftengine.libraries.antigrieflib.Flag;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Custom CraftEngine {@link BukkitBlockBehavior} binding a CraftEngine custom block
 * to an {@link AetherChestsPlugin} profile while handling open/close state and sounds.
 */
public final class AetherChestBlockBehavior extends BukkitBlockBehavior implements EntityBlock, WorldlyContainerHolder {

    public static final BlockBehaviorFactory<AetherChestBlockBehavior> FACTORY = new Factory();

    public final @Nullable String configuredProfileId;
    public final @Nullable SoundData openSound;
    public final @Nullable SoundData closeSound;
    public final @Nullable Property<Direction> facingProperty;
    public final @Nullable Property<Boolean> openProperty;

    private int controllerId;

    private AetherChestBlockBehavior(
            BlockDefinition blockDefinition,
            @Nullable String configuredProfileId,
            @Nullable SoundData openSound,
            @Nullable SoundData closeSound,
            @Nullable Property<Direction> facingProperty,
            @Nullable Property<Boolean> openProperty
    ) {
        super(blockDefinition);
        this.configuredProfileId = configuredProfileId;
        this.openSound = openSound;
        this.closeSound = closeSound;
        this.facingProperty = facingProperty;
        this.openProperty = openProperty;
    }

    @Override
    public BlockEntityController createBlockEntityController(BlockEntity blockEntity) {
        return new AetherChestBlockController(blockEntity, this);
    }

    @Override
    public void initControllerId(int id) {
        this.controllerId = id;
    }

    public int controllerId() {
        return controllerId;
    }

    public String blockId() {
        return super.blockDefinition.id().asString();
    }

    @Override
    public ImmutableBlockState updateStateForPlacement(BlockPlaceContext context, ImmutableBlockState state) {
        ImmutableBlockState result = state;
        if (this.facingProperty != null) {
            result = result.with(this.facingProperty, context.getHorizontalDirection().opposite());
        }
        if (this.openProperty != null) {
            result = result.with(this.openProperty, false);
        }
        return result;
    }

    @Override
    public InteractionResult useWithoutItem(UseOnContext context, ImmutableBlockState state) {
        net.momirealms.craftengine.core.entity.player.Player cePlayer = context.getPlayer();
        if (cePlayer == null) {
            return InteractionResult.SUCCESS_AND_CANCEL;
        }
        BlockPos pos = context.getClickedPos();
        World bukkitWorld = (World) context.getLevel().platformWorld();
        Location location = new Location(bukkitWorld, pos.x(), pos.y(), pos.z());
        Player bukkitPlayer = (Player) cePlayer.platformPlayer();

        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        if (plugin != null) {
            if (!plugin.getProtectionService().canOpenContainer(bukkitPlayer, location.getBlock(), null, false)) {
                return InteractionResult.SUCCESS_AND_CANCEL;
            }
        } else if (!BukkitCraftEngine.instance().antiGriefProvider().test(bukkitPlayer, Flag.OPEN_CONTAINER, location)) {
            return InteractionResult.SUCCESS_AND_CANCEL;
        }

        AetherChestBlockController controller = resolveController(context.getLevel().storageWorld(), pos);
        if (controller == null) {
            return InteractionResult.FAIL;
        }
        AbstractAetherChest chest = controller.ensureChest(bukkitPlayer.getUniqueId(), bukkitPlayer.getName());
        if (chest == null) {
            if (plugin != null) {
                plugin.getLogger().warning("No profile configured in chests/*.yml for CraftEngine chest block '" + blockId() + "'.");
            }
            return InteractionResult.FAIL;
        }
        if (chest.isLinkedInvalidated() || chest.isPendingDestroy()) {
            if (plugin != null) {
                plugin.getMessageService().send(bukkitPlayer, "linked.invalidated");
            }
            return InteractionResult.SUCCESS_AND_CANCEL;
        }
        String ownPerm = chest.getProfile().interaction().openPermission();
        AbstractAetherChest backing = chest.resolveBackingChest();
        String backingPerm = (backing != null && backing != chest)
                ? backing.getProfile().interaction().openPermission()
                : null;
        if ((ownPerm != null && !ownPerm.isEmpty() && !bukkitPlayer.hasPermission(ownPerm))
                || (backingPerm != null && !backingPerm.isEmpty() && !bukkitPlayer.hasPermission(backingPerm))) {
            if (plugin != null) {
                plugin.getMessageService().send(bukkitPlayer, "common.no-permission");
            }
            return InteractionResult.SUCCESS_AND_CANCEL;
        }
        chest.refreshOwnerChain(bukkitPlayer);
        chest.openPage(bukkitPlayer, 0);
        return InteractionResult.SUCCESS_AND_CANCEL;
    }

    @Override
    public Object getContainer(Object thisBlock, Object[] args) {
        AetherChestBlockController controller = resolveNmsController(args);
        return controller == null ? null : controller.getOrCreateWorldlyContainer();
    }

    @Override
    public boolean hasAnalogOutputSignal(Object thisBlock, Object[] args) {
        return true;
    }

    @Override
    public int getAnalogOutputSignal(Object thisBlock, Object[] args) {
        AetherChestBlockController controller = resolveNmsController(args);
        AbstractAetherChest chest = controller == null ? null : controller.getBoundChest();
        return chest == null ? 0 : chest.computeRedstoneSignal();
    }

    @Override
    public void affectNeighborsAfterRemoval(Object thisBlock, Object[] args) {
        super.affectNeighborsAfterRemoval(thisBlock, args);
        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        if (plugin != null) {
            plugin.getNmsBridge().updateNeighborsForOutputSignal(args);
        }
    }

    public @Nullable ChestProfile resolveProfile(AetherChestsPlugin plugin) {
        PluginConfig config = plugin.getPluginConfig();
        if (this.configuredProfileId != null && !this.configuredProfileId.isBlank()) {
            ChestProfile explicit = config.profile(this.configuredProfileId);
            if (explicit == null) {
                plugin.getLogger().warning("CraftEngine block '" + blockId()
                        + "' specifies profile='" + this.configuredProfileId
                        + "', which does not exist in chests/*.yml.");
            }
            return explicit;
        }
        return config.profileByCraftEngineBlock(blockId());
    }

    private @Nullable AetherChestBlockController resolveNmsController(Object[] args) {
        AetherChestsPlugin plugin = CraftEngineHookImpl.getPlugin();
        if (plugin == null) {
            return null;
        }
        NativeBlockRef ref = plugin.getNmsBridge().extractCallbackBlockRef(args);
        if (ref == null || ref.world() == null) {
            return null;
        }
        CEWorld ceWorld = BukkitAdaptor.adapt(ref.world()).storageWorld();
        return resolveController(ceWorld, new BlockPos(ref.x(), ref.y(), ref.z()));
    }

    private @Nullable AetherChestBlockController resolveController(@Nullable CEWorld ceWorld, BlockPos pos) {
        if (ceWorld == null) {
            return null;
        }
        BlockEntity blockEntity = ceWorld.getBlockEntityAtIfLoaded(pos);
        return blockEntity == null ? null : blockEntity.controller.getAt(AetherChestBlockController.class, this.controllerId);
    }

    private static final class Factory implements BlockBehaviorFactory<AetherChestBlockBehavior> {

        @Override
        public AetherChestBlockBehavior create(BlockDefinition block, ConfigSection section) {
            String profileId = section.getString("profile");
            ConfigSection soundSection = section.getSection("sounds");
            SoundData openSound = soundSection == null ? null : soundSection.getValue(
                    "open", v -> SoundData.fromConfig(v, SoundData.SoundValue.FIXED_0_5, SoundData.SoundValue.RANGED_0_9_1));
            SoundData closeSound = soundSection == null ? null : soundSection.getValue(
                    "close", v -> SoundData.fromConfig(v, SoundData.SoundValue.FIXED_0_5, SoundData.SoundValue.RANGED_0_9_1));

            return new AetherChestBlockBehavior(
                    block,
                    profileId,
                    openSound,
                    closeSound,
                    BlockBehaviorFactory.getOptionalProperty(block, "facing", Direction.class),
                    BlockBehaviorFactory.getOptionalProperty(block, "open", Boolean.class)
            );
        }
    }
}
