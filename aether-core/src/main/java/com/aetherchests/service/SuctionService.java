package com.aetherchests.service;

import com.aetherchests.AetherChestsPlugin;
import com.aetherchests.api.hook.StackerProvider;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.chest.AbstractAetherChest;
import com.aetherchests.chest.RegularAetherChest;
import com.aetherchests.chest.StorageUnitChest;
import com.aetherchests.platform.SuctionWorkspaceHandle;
import com.aetherchests.util.ItemUtil;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Pure Paper spatial auto-suction orchestrator delegating zero-copy native entity scans and
 * chunk batch indexing to {@link com.aetherchests.platform.NmsPlatformBridge}, while handling
 * third-party stacker fallbacks cleanly.
 */
public final class SuctionService {

    private final AetherChestsPlugin plugin;

    public SuctionService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public static boolean isContainerFull(AbstractAetherChest chest) {
        if (chest.isLinkedInvalidated() || chest.isPendingDestroy()) {
            return true;
        }
        AbstractAetherChest target = chest.resolveBackingChest();
        if (target instanceof RegularAetherChest regular) {
            return regular.isStrictlyFull();
        }
        if (target instanceof StorageUnitChest storage) {
            return storage.isFull();
        }
        return false;
    }

    public boolean collectChunkItems(@Nullable World world, @Nullable List<AbstractAetherChest> chests) {
        return collectChunkItems(world, chests, null);
    }

    public boolean collectChunkItems(
            @Nullable World world,
            @Nullable List<AbstractAetherChest> chests,
            @Nullable SuctionWorkspaceHandle scratch
    ) {
        if (plugin == null || world == null || chests == null || chests.isEmpty()) {
            return false;
        }
        return plugin.getNmsBridge().collectChunkItems(world, chests, scratch);
    }

    public boolean collectNearbyItems(
            @Nullable World world,
            @Nullable AbstractAetherChest chest,
            ChestProfile profile
    ) {
        if (plugin == null || world == null || chest == null || !profile.suction().enabled()
                || chest.isRemoved() || isContainerFull(chest)) {
            return false;
        }
        return plugin.getNmsBridge().collectNearbyItems(world, chest);
    }

    public static void spawnSuctionParticle(World world, double x, double y, double z) {
        world.spawnParticle(
                Particle.CLOUD,
                x,
                y + 0.2,
                z,
                2,
                0.05,
                0.05,
                0.05,
                0.01
        );
    }

    public static boolean hasItemFilters(ChestProfile.SuctionSpec suction) {
        return !suction.whitelist().isEmpty() || !suction.blacklist().isEmpty();
    }

    public static boolean passesWhitelistBlacklist(ChestProfile profile, Material type) {
        ChestProfile.SuctionSpec suction = profile.suction();
        if (!suction.whitelist().isEmpty() && !suction.whitelist().matches(type)) {
            return false;
        }
        return !suction.blacklist().matches(type);
    }

    public boolean tryAbsorbBukkitPrechecked(
            AbstractAetherChest chest,
            World world,
            Item item,
            ItemStack rawStack,
            double itemX,
            double itemY,
            double itemZ
    ) {
        if (chest.isRemoved() || !isItemPickupable(item)) {
            return false;
        }

        StackerProvider stacker = plugin.getStackerProvider();
        int totalAmount = stacker.getItemAmount(item);
        if (totalAmount <= 0) {
            return false;
        }

        int absorbed;
        AbstractAetherChest target = chest.resolveBackingChest();
        if (target instanceof StorageUnitChest storage) {
            absorbed = storage.depositUpTo(rawStack, totalAmount);
        } else if (target instanceof RegularAetherChest regular) {
            absorbed = regular.tryAddTemplate(plugin.getNmsBridge().createItemTemplate(rawStack), totalAmount);
        } else {
            List<ItemStack> stacks = ItemUtil.splitToStacks(rawStack, totalAmount);
            Map<Integer, ItemStack> leftovers = target.addItems(stacks.toArray(ItemStack[]::new));
            int leftoverAmount = leftovers.values().stream().mapToInt(ItemStack::getAmount).sum();
            absorbed = totalAmount - leftoverAmount;
        }

        if (absorbed <= 0) {
            return false;
        }

        int remaining = totalAmount - absorbed;
        if (remaining <= 0) {
            spawnSuctionParticle(world, itemX, itemY, itemZ);
            stacker.removeItem(item);
        } else {
            stacker.setItemAmount(item, remaining);
        }
        return true;
    }

    private boolean isItemPickupable(Item item) {
        return !item.isDead()
                && item.isValid()
                && item.canPlayerPickup()
                && item.getPickupDelay() < plugin.getPluginConfig().getMaximumPickupDelay();
    }
}
