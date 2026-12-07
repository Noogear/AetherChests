package com.aether.chests.chest;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.platform.AetherInventoryHolder;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SuctionBounds;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.common.metrics.SlidingWindowCounter;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Shared base implementation for custom chests with dirty tracking and Folia region tick lifecycle.
 */
public abstract class AbstractAetherChest implements AetherChest {

    public static final UUID UNKNOWN_PLACER = new UUID(0L, 0L);

    public enum MachineStatus {
        ACTIVE,
        PAUSED_BANK_FULL,
        PAUSED_NO_ACCESS,
        PAUSED_REVIEW_LOCKED,
        TENANT_SHARING
    }

    private static final long OWNER_ALERT_COOLDOWN_MS = 300_000L;

    private static final long TICK_PHASE_MODULUS = 240L;
    private static final long MAX_SUCTION_BACKOFF_CAP_TICKS = 40L;
    private static final int BACKOFF_TIER_1_MISSES = 6;
    private static final int BACKOFF_TIER_2_MISSES = 12;
    private static final String[] OWNER_TITLE_TOKENS = {
            "{owner}", "<owner>",
            "{placer}", "<placer>",
            "{parent_owner}", "<parent_owner>"
    };
    private static final String[] PAGE_OR_PARENT_TITLE_TOKENS = {
            "{page}", "<page>",
            "{pages}", "<pages>",
            "{parent_name}", "<parent_name>"
    };

    protected final AetherChestsPlugin plugin;
    protected volatile UUID placer;
    protected volatile @Nullable String placerName;
    protected final BlockPos position;
    protected volatile ChestProfile profile;

    protected final AtomicBoolean dirty = new AtomicBoolean(false);
    protected final AtomicBoolean removed = new AtomicBoolean(false);
    private final AtomicBoolean autoSellInProgress = new AtomicBoolean(false);

    private final Set<UUID> activeViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> switchingViewers = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean carrierOpen = new AtomicBoolean(false);

    private volatile @Nullable BlockEntityHandle blockEntity;
    protected volatile @Nullable SuctionBounds suctionBounds;
    private volatile @Nullable Object cachedNativeAabb;
    private volatile boolean customCarrier = false;
    private volatile @Nullable SlidingWindowCounter salesTracker;

    protected AbstractAetherChest(
            AetherChestsPlugin plugin,
            UUID placer,
            @Nullable String placerName,
            BlockPos position,
            ChestProfile profile
    ) {
        this.plugin = plugin;
        this.placer = placer != null ? placer : UNKNOWN_PLACER;
        this.placerName = sanitizeOrResolvePlacerName(this.placer, placerName);
        this.position = position;
        this.profile = profile;
        this.suctionBounds = computeSuctionBounds(position, profile);
    }

    protected static @Nullable String sanitizeOrResolvePlacerName(UUID placer, @Nullable String providedName) {
        if (providedName != null && !providedName.isBlank()) {
            return providedName.trim();
        }
        if (placer == null || UNKNOWN_PLACER.equals(placer) || Bukkit.getServer() == null) {
            return null;
        }
        String resolved = Bukkit.getOfflinePlayer(placer).getName();
        return resolved != null && !resolved.isBlank() ? resolved : null;
    }

    public static boolean hasOwnerPlaceholders(@Nullable String raw) {
        return HologramSpec.containsAnyToken(raw, OWNER_TITLE_TOKENS);
    }

    public static boolean hasPageOrParentPlaceholders(@Nullable String raw) {
        return HologramSpec.containsAnyToken(raw, PAGE_OR_PARENT_TITLE_TOKENS);
    }

    public static @Nullable SuctionBounds computeSuctionBounds(BlockPos pos, ChestProfile profile) {
        ChestProfile.SuctionSpec suction = profile.suction();
        if (!suction.enabled()) {
            return null;
        }
        double minX;
        double maxX;
        double minZ;
        double maxZ;
        if (suction.chunk()) {
            int chunkOriginX = (pos.x() >> 4) << 4;
            int chunkOriginZ = (pos.z() >> 4) << 4;
            minX = chunkOriginX;
            maxX = chunkOriginX + 16.0;
            minZ = chunkOriginZ;
            maxZ = chunkOriginZ + 16.0;
        } else {
            minX = pos.x() - suction.rangeX();
            maxX = pos.x() + 1.0 + suction.rangeX();
            minZ = pos.z() - suction.rangeZ();
            maxZ = pos.z() + 1.0 + suction.rangeZ();
        }
        double minY = pos.y() - suction.rangeY();
        double maxY = pos.y() + 1.0 + suction.rangeY();
        return new SuctionBounds(suction.chunk(), minX, minY, minZ, maxX, maxY, maxZ);
    }

    public @Nullable SuctionBounds getSuctionBounds() {
        return suctionBounds;
    }

    protected final void invalidateSuctionAabbCache() {
        this.cachedNativeAabb = null;
    }

    public @Nullable Object getOrCreateNativeAabb(Function<SuctionBounds, Object> factory) {
        SuctionBounds bounds = getSuctionBounds();
        if (bounds == null) {
            this.cachedNativeAabb = null;
            return null;
        }
        Object existing = this.cachedNativeAabb;
        if (existing == null) {
            existing = factory.apply(bounds);
            this.cachedNativeAabb = existing;
        }
        return existing;
    }

    private volatile long nextAutoSellAttempt;
    private int rejectedSales;
    private volatile @Nullable String autoSellStatus;
    private volatile MachineStatus machineStatus = MachineStatus.ACTIVE;
    private volatile long lastOwnerAlertMs = 0L;
    private final java.util.concurrent.atomic.AtomicLong contentRevision = new java.util.concurrent.atomic.AtomicLong(1L);
    private volatile long lastUnsellableRevision = -1L;
    private volatile long lastUnsellablePriceEpoch = -1L;

    public @Nullable String autoSellStatus() { return autoSellStatus; }

    public MachineStatus machineStatus() { return machineStatus; }

    public long contentRevision() { return contentRevision.get(); }

    public void bumpContentRevision() {
        contentRevision.incrementAndGet();
    }

    public boolean isUnchangedUnsellable(long priceEpoch) {
        return lastUnsellableRevision >= 0L
                && lastUnsellableRevision == contentRevision.get()
                && lastUnsellablePriceEpoch == priceEpoch;
    }

    public void markUnsellableSnapshot(long snapshotRevision, long priceEpoch) {
        this.lastUnsellableRevision = snapshotRevision;
        this.lastUnsellablePriceEpoch = priceEpoch;
    }

    public void clearUnsellableSnapshot() {
        this.lastUnsellableRevision = -1L;
        this.lastUnsellablePriceEpoch = -1L;
    }

    public boolean isPausedForSales() {
        return machineStatus == MachineStatus.PAUSED_BANK_FULL
                || machineStatus == MachineStatus.PAUSED_NO_ACCESS
                || machineStatus == MachineStatus.PAUSED_REVIEW_LOCKED;
    }

    public boolean shouldAlertOwner(long nowMs) {
        if (lastOwnerAlertMs > 0L && (nowMs - lastOwnerAlertMs) < OWNER_ALERT_COOLDOWN_MS) {
            return false;
        }
        lastOwnerAlertMs = nowMs;
        return true;
    }

    public long nextBackoffSeconds() {
        return switch (Math.min(2, Math.max(0, rejectedSales - 1))) {
            case 0 -> 2L;
            case 1 -> 10L;
            default -> 60L;
        };
    }

    public boolean updateAutoSellStatus(@Nullable String reason) {
        boolean changed = !java.util.Objects.equals(autoSellStatus, reason);
        autoSellStatus = reason;
        if (reason == null) {
            machineStatus = MachineStatus.ACTIVE;
            nextAutoSellAttempt = 0;
            rejectedSales = 0;
        } else if ("sell.status-tenant-sharing".equals(reason)) {
            machineStatus = MachineStatus.TENANT_SHARING;
            nextAutoSellAttempt = 0;
            rejectedSales = 0;
        } else {
            machineStatus = switch (reason) {
                case "sell.status-bank-full" -> MachineStatus.PAUSED_BANK_FULL;
                case "sell.status-no-access" -> MachineStatus.PAUSED_NO_ACCESS;
                case "sell.status-review-locked" -> MachineStatus.PAUSED_REVIEW_LOCKED;
                default -> MachineStatus.ACTIVE;
            };
            long seconds = switch (Math.min(2, rejectedSales++)) {
                case 0 -> 2;
                case 1 -> 10;
                default -> 60;
            };
            nextAutoSellAttempt = System.currentTimeMillis() + seconds * 1_000;
        }
        return changed;
    }

    public void wakeAutoSell() {
        nextAutoSellAttempt = 0;
        rejectedSales = 0;
        clearUnsellableSnapshot();
    }

    public boolean tryBeginAutoSell() {
        return System.currentTimeMillis() >= nextAutoSellAttempt && autoSellInProgress.compareAndSet(false, true);
    }

    public void endAutoSell() {
        autoSellInProgress.set(false);
    }

    public AbstractAetherChest resolveBackingChest() {
        return this;
    }

    public ChestProfile getEffectiveProfile() {
        return this.profile;
    }

    public ChestProfile getVisualParticleProfile() {
        return this.profile;
    }

    public ChestProfile getVisualHologramProfile() {
        return this.profile;
    }

    public SlidingWindowCounter getOrCreateSalesTracker() {
        SlidingWindowCounter current = this.salesTracker;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.salesTracker == null) {
                this.salesTracker = new SlidingWindowCounter();
            }
            return this.salesTracker;
        }
    }

    public void recordRecentSale(int soldItems, BigDecimal revenue) {
        if (plugin == null || !plugin.getHologramService().isActive() || soldItems <= 0 || revenue == null || revenue.signum() <= 0) {
            return;
        }
        getOrCreateSalesTracker().record(
                System.currentTimeMillis(),
                plugin.getPluginConfig().hologram().salesWindowMillis(),
                soldItems,
                revenue
        );
    }

    public void queryRecentSales(long nowMs, long windowMillis, long[] out) {
        SlidingWindowCounter tracker = this.salesTracker;
        if (tracker == null) {
            out[0] = 0L;
            out[1] = 0L;
            return;
        }
        tracker.queryWindow(nowMs, windowMillis, out);
    }

    public boolean isLinkedInvalidated() {
        return false;
    }

    public boolean isPendingDestroy() {
        return false;
    }

    @Override
    public UUID getPlacer() {
        return placer;
    }

    @Override
    public @Nullable String getPlacerName() {
        return placerName;
    }

    @Override
    public String getOwnerName() {
        return resolveOwnerDisplayName();
    }

    public String resolveOwnerDisplayName() {
        String cached = this.placerName;
        if (cached != null && !cached.isBlank()) {
            return cached;
        }
        UUID ownerId = this.placer;
        if (ownerId != null && !UNKNOWN_PLACER.equals(ownerId) && Bukkit.getServer() != null) {
            String resolved = Bukkit.getOfflinePlayer(ownerId).getName();
            if (resolved != null && !resolved.isBlank()) {
                this.placerName = resolved;
                if (!removed.get()) {
                    markDirty();
                }
                return resolved;
            }
        }
        if (plugin != null && plugin.getMessageService() != null) {
            String localized = plugin.getMessageService().raw("common.unknown-owner");
            if (!localized.isEmpty()) {
                return localized;
            }
        }
        return UNKNOWN_OWNER_NAME;
    }

    public boolean isOwnedBy(@Nullable UUID playerId) {
        return playerId != null && !UNKNOWN_PLACER.equals(playerId) && playerId.equals(this.placer);
    }

    public void setPlacer(UUID placer, @Nullable String placerName) {
        if (placer == null) {
            return;
        }
        String resolvedName = sanitizeOrResolvePlacerName(placer, placerName);
        boolean changed = !Objects.equals(this.placer, placer)
                || (resolvedName != null && !Objects.equals(this.placerName, resolvedName));
        this.placer = placer;
        if (resolvedName != null) {
            this.placerName = resolvedName;
        }
        if (changed) {
            onOwnerUpdated();
        }
    }

    public final void refreshOwnerChain(@Nullable Player player) {
        if (player == null) {
            return;
        }
        refreshOwnerIfMatches(player);
        AbstractAetherChest backing = resolveBackingChest();
        if (backing != this) {
            backing.refreshOwnerIfMatches(player);
        }
    }

    public boolean refreshOwnerIfMatches(@Nullable Player player) {
        if (player == null || !isOwnedBy(player.getUniqueId())) {
            return false;
        }
        String currentName = player.getName();
        if (currentName != null && !currentName.isBlank() && !currentName.equals(this.placerName)) {
            this.placerName = currentName;
            markDirty();
            onOwnerUpdated();
            return true;
        }
        return false;
    }

    protected void onOwnerUpdated() {
    }

    public BlockPos getPosition() {
        return position;
    }

    @Override
    public Location getLocation() {
        Location loc = position.toLocation();
        if (loc == null) {
            throw new IllegalStateException("World '" + position.world() + "' is not loaded for chest " + position);
        }
        return loc;
    }

    @Override
    public ChestProfile getProfile() {
        return profile;
    }

    public void updateProfile(ChestProfile newProfile) {
        this.profile = newProfile;
        this.suctionBounds = computeSuctionBounds(position, newProfile);
        invalidateSuctionAabbCache();
        invalidateCapacityCache();
        bumpContentRevision();
        onProfileUpdated(newProfile);
        if (plugin != null) {
            plugin.getChestManager().syncChestTicker(this);
            plugin.getHologramService().onChestProfileUpdated(this);
        }
    }

    public void invalidateCapacityCache() {
        bumpContentRevision();
    }

    protected void onProfileUpdated(ChestProfile newProfile) {
    }

    @Override
    public ChestType getChestType() {
        return profile.chestType();
    }

    @Override
    public void markDirty() {
        bumpContentRevision();
        if (!dirty.get()) {
            dirty.set(true);
        }
    }

    public boolean isDirty() {
        return dirty.get();
    }

    public boolean consumeDirty() {
        return dirty.getAndSet(false);
    }

    @Override
    public boolean isRemoved() {
        return removed.get();
    }

    public void markRemoved() {
        removed.set(true);
        activeViewers.clear();
        switchingViewers.clear();
        carrierOpen.set(false);
        cancelTickTask();
    }

    public boolean isCustomCarrier() {
        return customCarrier;
    }

    public void setCustomCarrier(boolean customCarrier) {
        this.customCarrier = customCarrier;
    }

    public void markPageSwitching(UUID playerId) {
        switchingViewers.add(playerId);
    }

    public void handlePlayerOpen(Player player) {
        if (removed.get() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        refreshOwnerIfMatches(player);
        UUID uuid = player.getUniqueId();
        switchingViewers.remove(uuid);
        activeViewers.add(uuid);
        if (customCarrier && carrierOpen.compareAndSet(false, true)) {
            applyCarrierOpenState(true, player);
        }
        wakeOpenParticlesIfNeeded();
    }

    public void wakeOpenParticlesIfNeeded() {
        if (!getVisualParticleProfile().visuals().openParticles().isEmpty() && !removed.get()) {
            plugin.getChestManager().syncChestTicker(this);
        }
    }

    public void prepareForMenuOpen() {
    }

    public void handlePlayerClose(Player player, boolean checkNextTick) {
        UUID uuid = player.getUniqueId();
        boolean wasSwitching = switchingViewers.remove(uuid);
        if (!activeViewers.contains(uuid)) {
            return;
        }

        if (wasSwitching || checkNextTick) {
            plugin.getScheduler().runForEntityLater(player, () -> finalizeViewerClose(player, uuid), null, 1L);
            return;
        }
        removeViewerAndSync(player, uuid);
    }

    public void forceCloseCarrierState() {
        activeViewers.clear();
        switchingViewers.clear();
        if (customCarrier && carrierOpen.compareAndSet(true, false)) {
            applyCarrierOpenState(false, null);
        }
    }

    public boolean hasActiveNonSpectatorViewers() {
        pruneStaleViewers();
        return !activeViewers.isEmpty();
    }

    private void finalizeViewerClose(Player player, UUID uuid) {
        if (player.isOnline()) {
            Inventory top = player.getOpenInventory().getTopInventory();
            if (top.getHolder(false) instanceof AetherInventoryHolder holder && holder.getChest() == this) {
                return;
            }
        }
        removeViewerAndSync(player.isOnline() ? player : null, uuid);
    }

    private void removeViewerAndSync(@Nullable Player player, UUID uuid) {
        activeViewers.remove(uuid);
        pruneStaleViewers();
        if (activeViewers.isEmpty()) {
            if (customCarrier && carrierOpen.compareAndSet(true, false)) {
                applyCarrierOpenState(false, player);
            }
            if (!removed.get() && !needsTicking()) {
                plugin.getChestManager().unregisterChestTicker(this);
            }
        }
    }

    private void pruneStaleViewers() {
        activeViewers.removeIf(id -> {
            Player online = Bukkit.getPlayer(id);
            return online == null || !online.isOnline() || online.getGameMode() == GameMode.SPECTATOR;
        });
    }

    private void applyCarrierOpenState(boolean open, @Nullable Player actor) {
        Location loc = position.toLocation();
        if (loc == null || !loc.isChunkLoaded()) {
            return;
        }
        Runnable task = () -> {
            if (removed.get() && open) {
                return;
            }
            if (open) {
                plugin.getCarrierBridge().syncOpenState(this, true);
                plugin.getCarrierBridge().playOpenSound(loc);
                loc.getWorld().sendGameEvent(actor, GameEvent.CONTAINER_OPEN, loc.toVector());
            } else {
                plugin.getCarrierBridge().syncOpenState(this, false);
                plugin.getCarrierBridge().playCloseSound(loc);
                loc.getWorld().sendGameEvent(actor, GameEvent.CONTAINER_CLOSE, loc.toVector());
            }
        };
        plugin.getScheduler().runHereOrAtLocation(loc, task);
    }

    public @Nullable BlockEntityHandle getBlockEntity() {
        return blockEntity;
    }

    public void setBlockEntity(@Nullable BlockEntityHandle blockEntity) {
        this.blockEntity = blockEntity;
    }

    public List<HumanEntity> getBlockEntityViewers() {
        BlockEntityHandle be = this.blockEntity;
        if (be != null) {
            return be.getViewers();
        }
        pruneStaleViewers();
        if (activeViewers.isEmpty()) {
            return Collections.emptyList();
        }
        List<HumanEntity> viewers = new ArrayList<>(activeViewers.size());
        for (UUID id : activeViewers) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline() && player.getGameMode() != GameMode.SPECTATOR) {
                viewers.add(player);
            }
        }
        return viewers;
    }

    public boolean needsTicking() {
        if (removed.get() || isLinkedInvalidated() || isPendingDestroy()) {
            return false;
        }
        ChestProfile functional = getEffectiveProfile();
        ChestProfile particleProfile = getVisualParticleProfile();
        return !particleProfile.visuals().idleParticles().isEmpty()
                || functional.suction().enabled()
                || functional.sell().enabled()
                || (!particleProfile.visuals().openParticles().isEmpty() && isCurrentlyOpen());
    }

    public void startTickTaskIfNeeded() {
        plugin.getChestManager().syncChestTicker(this);
    }

    public boolean isCurrentlyOpen() {
        return hasActiveNonSpectatorViewers()
                || (!customCarrier && blockEntity != null && blockEntity.getViewingCount() > 0);
    }

    public void cancelTickTask() {
        plugin.getChestManager().unregisterChestTicker(this);
    }

    public static long computeChunkPhaseOffset(@Nullable ChunkKey chunkKey) {
        if (chunkKey == null) {
            return 0L;
        }
        return mixPhaseHash((chunkKey.chunkX() * 73856093L) ^ (chunkKey.chunkZ() * 19349663L));
    }

    public static long computeBlockPhaseOffset(int x, int y, int z) {
        return mixPhaseHash((x * 73856093L) ^ (y * 83492791L) ^ (z * 19349663L));
    }

    private static long mixPhaseHash(long hash) {
        return Math.floorMod(hash, TICK_PHASE_MODULUS);
    }

    public static long computeEffectiveSuctionInterval(long baseInterval, int idleMisses) {
        long clampedBase = Math.max(1L, baseInterval);
        long maxCap = Math.max(clampedBase, Math.min(clampedBase * 3L, MAX_SUCTION_BACKOFF_CAP_TICKS));
        if (idleMisses >= BACKOFF_TIER_2_MISSES) {
            return Math.min(maxCap, clampedBase * 3L);
        }
        if (idleMisses >= BACKOFF_TIER_1_MISSES) {
            return Math.min(maxCap, clampedBase * 2L);
        }
        return clampedBase;
    }

    public boolean tickOnce(
            World world,
            boolean runParticles,
            boolean runSuction,
            boolean runSell
    ) {
        if (isLinkedInvalidated() || isPendingDestroy()) {
            return false;
        }
        ChestProfile current = getEffectiveProfile();
        if (runParticles) {
            ChestProfile particleProfile = getVisualParticleProfile();
            boolean hasIdle = !particleProfile.visuals().idleParticles().isEmpty();
            boolean hasOpenCfg = !particleProfile.visuals().openParticles().isEmpty();
            if (hasIdle || hasOpenCfg) {
                boolean isOpen = hasOpenCfg && isCurrentlyOpen();
                if (hasIdle || isOpen) {
                    plugin.getParticleService().spawnParticles(world, this.position, particleProfile, isOpen);
                }
            }
        }
        boolean foundCandidates = false;
        if (runSuction && current.suction().enabled()) {
            foundCandidates = plugin.getSuctionService().collectNearbyItems(world, this, current);
        }
        if (runSell && current.sell().enabled()) {
            plugin.getAutoSellService().processChest(this);
        }
        return foundCandidates;
    }

    public int computeRedstoneSignal() {
        if (isLinkedInvalidated() || isPendingDestroy() || !getEffectiveProfile().interaction().hasSignal()) {
            return 0;
        }
        return computeRawRedstoneSignal();
    }

    protected static int toComparatorSignal(double ratio) {
        if (ratio <= 0.0) {
            return 0;
        }
        double clamped = Math.min(1.0, ratio);
        return Math.min(15, (int) Math.floor(clamped * 14.0) + 1);
    }

    protected abstract int computeRawRedstoneSignal();

    public abstract Component getPageTitle(int page);

    public abstract PageContainer getPageContainer(int page);

    public abstract int getTotalSlotCount();

    public abstract boolean isNativeEmpty();

    public abstract net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getNativeAllItemsView();

    public abstract net.minecraft.world.item.ItemStack getNativeItem(int slot);

    public abstract void setNativeItem(int slot, net.minecraft.world.item.ItemStack nativeStack);

    public abstract net.minecraft.world.item.ItemStack removeNativeItem(int slot, int amount);

    public abstract net.minecraft.world.item.ItemStack removeNativeItemNoUpdate(int slot);

    public abstract int[] getSlotsForFace(@Nullable BlockFace side);

    public abstract boolean canPlaceNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack nativeStack, @Nullable BlockFace dir);

    public abstract boolean canTakeNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack nativeStack, @Nullable BlockFace dir);

    protected final void handleOutsideClickPaging(InventoryClickEvent event, int totalPages) {
        if (event.getSlotType() != org.bukkit.event.inventory.InventoryType.SlotType.OUTSIDE || totalPages <= 1) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int current = getPageIndex(event.getView().getTopInventory());
        if (current < 0) {
            return;
        }
        if (event.getClick() == org.bukkit.event.inventory.ClickType.LEFT && current > 0) {
            openPage(player, current - 1);
            if (plugin != null) {
                plugin.getPluginConfig().sounds().pageTurn().play(player);
            }
        } else if (event.getClick() == org.bukkit.event.inventory.ClickType.RIGHT && current + 1 < totalPages) {
            openPage(player, current + 1);
            if (plugin != null) {
                plugin.getPluginConfig().sounds().pageTurn().play(player);
            }
        }
    }

    public abstract void handleInventoryClick(InventoryClickEvent event);

    public abstract void onBreak(@Nullable Player breaker, BlockBreakEvent event);

    public abstract ChestSnapshot createSnapshot();
}
