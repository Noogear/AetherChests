package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.sell.SellChestEvent;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SlotItemSnapshot;
import com.aether.chests.util.ItemUtil;
import com.aether.economy.MoneyMath128;
import com.aether.economy.MoneyMath128.Rounding;
import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.AnchorLocation;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyError;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.IncomeRequest;
import com.aether.economy.ledger.RoutedTransferReceipt;
import com.aether.economy.ledger.TxChannel;
import com.aether.economy.pricing.PricingEngineSPI;
import com.aether.economy.pricing.PricingEngineSPI.CommittedLine;
import com.aether.economy.pricing.PricingEngineSPI.MarginalBatchQuote;
import com.aether.economy.pricing.PricingEngineSPI.MarginalItem;
import com.aether.economy.pricing.PricingEngineSPI.MarginalLineQuote;
import com.aether.economy.pricing.PricingEngineSPI.TradeCommit;
import com.aether.economy.pricing.PricingEngineSPI.TradeSide;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemComponents;
import com.aether.loop.GroupBackoffScheduler;
import com.aether.runtime.spatial.BlockPos;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-throughput auto-sell coordinator powered by ABI-v3 {@link PricingEngineSPI} (batch marginal
 * pricing + epoch-driven O(1) cache invalidation) and {@link EconomyLedgerService#routeIncome(IncomeRequest)}.
 */
public final class AutoSellService {

    private final AetherChestsPlugin plugin;
    private final AtomicLong localEpoch = new AtomicLong(1L);

    private record PausedSale(UUID ownerId, AbstractAetherChest anchor) {}
    private record SoldRecord(ItemStack prototype, int quantity, long netMinor, int scale) {}

    private final GroupBackoffScheduler<BlockPos, UUID, PausedSale> pausedSales = new GroupBackoffScheduler<>();
    private volatile @Nullable ScheduledTask backoffTicker;

    public AutoSellService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        startBackoffWheel();
    }

    private void startBackoffWheel() {
        if (plugin == null || plugin.getScheduler() == null) {
            return;
        }
        this.backoffTicker = plugin.getScheduler().runGlobalTimer(task ->
                pausedSales.advanceOneTick(err -> plugin.getSLF4JLogger().warn("Chest backoff retry error", err)),
                20L, 20L);
    }

    public void close() {
        if (backoffTicker != null) {
            backoffTicker.cancel();
            backoffTicker = null;
        }
        pausedSales.clear();
    }

    public void invalidatePlayer(UUID playerId) {
        localEpoch.incrementAndGet();
    }

    public void invalidateLimitCache() {
        localEpoch.incrementAndGet();
    }

    /** Event-driven epoch: zero wall-clock polling; updates immediately on catalog/price/limit changes. */
    public long priceEpoch() {
        long spiEpoch = 0L;
        if (Bukkit.getServer() != null) {
            PricingEngineSPI prices = Bukkit.getServicesManager().load(PricingEngineSPI.class);
            if (prices != null) {
                spiEpoch = prices.priceEpoch();
            }
        }
        return localEpoch.get() + CustomItemRegistry.epoch() + spiEpoch;
    }

    public int pausedCount() {
        return pausedSales.pendingCount();
    }

    public int pausedCountForOwner(@Nullable UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PausedSale paused : pausedSales.snapshotPayloads()) {
            if (ownerId.equals(paused.ownerId())) {
                count++;
            }
        }
        return count;
    }

    public void processChest(AbstractAetherChest chest) {
        if (chest.isRemoved() || chest.isLinkedInvalidated() || chest.isPendingDestroy()) {
            return;
        }
        AbstractAetherChest backing = chest.resolveBackingChest();
        ChestProfile profile = chest.getEffectiveProfile();
        ChestProfile.SellSpec sell = profile.sell();
        if (!sell.enabled() || !(backing instanceof RegularAetherChest regular)
                || backing.isRemoved() || backing.isNativeEmpty()) {
            return;
        }
        long currentEpoch = priceEpoch();
        if (backing.isUnchangedUnsellable(currentEpoch)) {
            return;
        }
        if (!backing.tryBeginAutoSell()) {
            return;
        }

        long snapshotRevision = backing.contentRevision();
        UUID ownerId = backing.getPlacer();
        OfflinePlayer owner = Bukkit.getOfflinePlayer(ownerId);
        boolean online = owner.isOnline();
        if (sell.onlineOnly() && !online) {
            backing.endAutoSell();
            return;
        }
        PricingEngineSPI prices = Bukkit.getServicesManager().load(PricingEngineSPI.class);
        EconomyLedgerService ledger = Bukkit.getServicesManager().load(EconomyLedgerService.class);
        Location location = regular.getPosition().toLocation();
        if (prices == null || ledger == null || location == null) {
            backing.endAutoSell();
            return;
        }

        List<ItemStack> consumedStacks = new ArrayList<>();
        try {
            List<SlotItemSnapshot> allSlots = collectSellCandidates(regular);
            List<SlotItemSnapshot> eligibleSlots = new ArrayList<>(allSlots.size());
            List<MarginalItem> batchItems = new ArrayList<>(allSlots.size());
            for (SlotItemSnapshot slot : allSlots) {
                ItemStack stack = slot.stack();
                if (!isSellCandidateAllowed(sell, stack)) {
                    continue;
                }
                int idx = eligibleSlots.size();
                eligibleSlots.add(slot);
                batchItems.add(new MarginalItem(idx, stack.asOne(), stack.getAmount()));
            }
            if (batchItems.isEmpty()) {
                backing.markUnsellableSnapshot(snapshotRevision, currentEpoch);
                return;
            }

            MarginalBatchQuote batch = prices.quoteBatch(TradeSide.SELL, TxChannel.SELL_CHEST, ownerId, batchItems);
            if (batch.isEmpty()) {
                backing.markUnsellableSnapshot(snapshotRevision, currentEpoch);
                return;
            }

            double baseMult = online ? sell.multiplier() : sell.multiplier() * sell.offlineMultiplier();
            List<CommittedLine> committedLines = new ArrayList<>(batch.lines().size());
            List<SoldRecord> soldRecords = new ArrayList<>(batch.lines().size());
            Map<CurrencyId, Long> payouts = new LinkedHashMap<>();

            for (MarginalLineQuote line : batch.lines()) {
                if (line.acceptedQty() <= 0 || (line.netMinor() <= 0L && line.overflowMinor() <= 0L)) {
                    continue;
                }
                int idx = line.slot();
                if (idx < 0 || idx >= eligibleSlots.size()) {
                    continue;
                }
                SlotItemSnapshot slot = eligibleSlots.get(idx);
                ItemStack stack = slot.stack();
                CurrencySpec spec = ledger.currencies().require(line.currency());

                SellChestEvent event = new SellChestEvent(
                        regular, stack.clone(), BigDecimal.valueOf(line.netMinor(), spec.scale()),
                        baseMult, line.acceptedQty()
                );
                Bukkit.getPluginManager().callEvent(event);
                int finalQty = Math.min(line.acceptedQty(), event.getConsumedAmount());
                double finalMult = event.getMultiplier();
                if (event.isCancelled() || finalQty <= 0) {
                    continue;
                }

                long scaledNet = scaleQuantityAndMultiplier(line.netMinor(), line.acceptedQty(), finalQty, finalMult);
                long scaledGross = scaleQuantityAndMultiplier(line.grossMinor(), line.acceptedQty(), finalQty, finalMult);
                long scaledOverflow = line.overflowCurrency() != null && line.overflowMinor() > 0L
                        ? scaleQuantityAndMultiplier(line.overflowMinor(), line.acceptedQty(), finalQty, finalMult)
                        : 0L;
                if (scaledNet <= 0L && scaledOverflow <= 0L) {
                    continue;
                }

                if (!regular.consumeSlotForSale(slot.pageIndex(), slot.slot(), stack, finalQty)) {
                    continue;
                }
                consumedStacks.add(stack.asQuantity(finalQty));
                if (scaledNet > 0L) {
                    payouts.merge(line.currency(), scaledNet, Long::sum);
                }
                if (scaledOverflow > 0L && line.overflowCurrency() != null) {
                    payouts.merge(line.overflowCurrency(), scaledOverflow, Long::sum);
                }
                committedLines.add(new CommittedLine(
                        line.productOrPoolKey(), finalQty,
                        Math.max(scaledGross, scaledNet), scaledNet,
                        line.overflowCurrency(), scaledOverflow
                ));
                soldRecords.add(new SoldRecord(stack.asOne(), finalQty, scaledNet, spec.scale()));
            }

            if (consumedStacks.isEmpty() || payouts.isEmpty()) {
                if (!consumedStacks.isEmpty()) {
                    restore(regular, location, consumedStacks);
                }
                backing.markUnsellableSnapshot(snapshotRevision, currentEpoch);
                return;
            }

            BlockPos pos = regular.getPosition();
            AnchorLocation anchorLoc = new AnchorLocation(pos.world(), pos.x(), pos.y(), pos.z());
            String note = "sell_chest:" + profile.id();

            List<Map.Entry<CurrencyId, Long>> settledPayouts = new ArrayList<>(payouts.size());
            boolean tenantSharing = false;
            UUID rejectedIslandId = null;
            EconomyError failureError = null;

            for (var entry : payouts.entrySet()) {
                long amountMinor = entry.getValue();
                if (amountMinor <= 0L) continue;
                IncomeRequest req = new IncomeRequest(
                        UUID.randomUUID(),
                        TxChannel.SELL_CHEST,
                        "AetherChests",
                        entry.getKey(),
                        ownerId,
                        ownerId,
                        null,
                        anchorLoc,
                        amountMinor,
                        AccountId.systemMint("sell_chest"),
                        true,
                        note
                );
                RoutedTransferReceipt receipt = ledger.routeIncome(req);
                if (!receipt.success()) {
                    failureError = receipt.error();
                    rejectedIslandId = receipt.islandId();
                    break;
                }
                settledPayouts.add(entry);
                if (receipt.rentDeltaMinor() > 0L) {
                    tenantSharing = true;
                }
            }

            if (failureError != null) {
                // Compensate any earlier currencies settled in this batch before restoring items
                for (var settled : settledPayouts) {
                    ledger.executeAtomic(new com.aether.economy.ledger.MultiLegTransfer(
                            UUID.randomUUID(), TxChannel.REFUND, "AetherChests", ownerId,
                            List.of(
                                    new com.aether.economy.ledger.LedgerLeg(AccountId.player(ownerId), settled.getKey(), -settled.getValue(), false, Long.MAX_VALUE),
                                    new com.aether.economy.ledger.LedgerLeg(AccountId.taxSink("sell_chest_rollback"), settled.getKey(), settled.getValue(), false, Long.MAX_VALUE)
                            ), true, "rollback"
                    ));
                }
                restore(regular, location, consumedStacks);
                updateStatus(regular, owner, mapErrorCode(failureError));
                schedulePausedRetry(regular, chest, rejectedIslandId, ownerId);
                return;
            }

            // Commit dynamic market volume & personal quotas
            prices.commitTrade(new TradeCommit(batch.quoteId(), TradeSide.SELL, TxChannel.SELL_CHEST, ownerId, committedLines));

            clearPausedSale(regular.getPosition());
            updateStatus(regular, owner, tenantSharing ? "tenant-sharing" : null);

            CurrencySpec primary = ledger.currencies().primary();
            long primaryAmount = payouts.getOrDefault(primary.id(), 0L);
            int totalSoldCount = 0;
            SellNotifierService notifier = plugin.getSellNotifierService();
            for (SoldRecord rec : soldRecords) {
                totalSoldCount += rec.quantity();
                if (notifier != null && rec.netMinor() > 0L) {
                    notifier.recordSale(ownerId, rec.prototype(), rec.quantity(), BigDecimal.valueOf(rec.netMinor(), rec.scale()));
                }
            }
            regular.recordRecentSale(totalSoldCount, BigDecimal.valueOf(primaryAmount, primary.scale()));
            playSaleSoundOnce(regular);
            plugin.invalidatePlayerPlaceholders(ownerId);
        } catch (RuntimeException e) {
            if (!consumedStacks.isEmpty()) {
                restore(regular, location, consumedStacks);
            }
            throw e;
        } finally {
            regular.endAutoSell();
        }
    }

    private static long scaleQuantityAndMultiplier(long baseMinor, int quotedQty, int finalQty, double multiplier) {
        if (baseMinor <= 0L || quotedQty <= 0 || finalQty <= 0 || multiplier <= 0.0 || !Double.isFinite(multiplier)) {
            return 0L;
        }
        long qtyAdjusted = finalQty == quotedQty
                ? baseMinor
                : MoneyMath128.multiplyDiv(baseMinor, finalQty, quotedQty, Rounding.FLOOR);
        if (multiplier == 1.0) {
            return qtyAdjusted;
        }
        double scaled = qtyAdjusted * multiplier;
        if (!Double.isFinite(scaled) || scaled <= 0.0) {
            return 0L;
        }
        return scaled >= (double) Long.MAX_VALUE ? Long.MAX_VALUE : (long) Math.floor(scaled);
    }

    private static @Nullable String mapErrorCode(EconomyError error) {
        return switch (error) {
            case CAPACITY -> "bank-cap-reached";
            case NO_PERMISSION -> "machine-no-access";
            default -> null;
        };
    }

    private static void restore(RegularAetherChest chest, Location location, List<ItemStack> items) {
        for (ItemStack item : items) {
            var leftovers = chest.addItems(item);
            for (ItemStack leftover : leftovers.values()) {
                location.getWorld().dropItemNaturally(location, leftover);
            }
        }
    }

    private void schedulePausedRetry(RegularAetherChest chest, AbstractAetherChest anchor, @Nullable UUID islandId, UUID ownerId) {
        BlockPos pos = chest.getPosition();
        long delaySeconds = chest.nextBackoffSeconds();
        pausedSales.schedule(pos, islandId, delaySeconds, new PausedSale(ownerId, anchor), (key, sale) -> {
            plugin.invalidatePlayerPlaceholders(sale.ownerId());
            triggerScheduledRetry(key, sale.anchor());
        });
        plugin.invalidatePlayerPlaceholders(ownerId);
    }

    private void clearPausedSale(BlockPos pos) {
        PausedSale removed = pausedSales.cancel(pos);
        if (removed != null) {
            plugin.invalidatePlayerPlaceholders(removed.ownerId());
        }
    }

    private void triggerScheduledRetry(BlockPos backingPos, AbstractAetherChest anchor) {
        Location location = anchor.getPosition().toLocation();
        if (location == null) {
            return;
        }
        plugin.getScheduler().runAtLocation(location, () -> {
            if (!location.isChunkLoaded() || anchor.isRemoved()) {
                return;
            }
            AbstractAetherChest backing = anchor.resolveBackingChest();
            if (backing == null || !backingPos.equals(backing.getPosition()) || backing.isRemoved()) {
                return;
            }
            if (!pausedSales.contains(backingPos)) processChest(anchor);
        });
    }

    public void bankSpaceFreed(UUID island) {
        pausedSales.wakeGroup(island, (id, sale) -> {
            plugin.invalidatePlayerPlaceholders(sale.ownerId());
            AbstractAetherChest anchor = sale.anchor();
            Location location = anchor.getPosition().toLocation();
            if (location == null) return;
            plugin.getScheduler().runAtLocation(location, () -> {
                if (!location.isChunkLoaded() || anchor.isRemoved() || pausedSales.contains(id)) return;
                AbstractAetherChest backing = anchor.resolveBackingChest();
                if (backing == null || !id.equals(backing.getPosition())) return;
                backing.wakeAutoSell();
                processChest(anchor);
            });
        });
    }

    private void updateStatus(AbstractAetherChest chest, OfflinePlayer owner, @Nullable String error) {
        String key = switch (error == null ? "" : error) {
            case "bank-cap-reached" -> "sell.status-bank-full";
            case "machine-no-access" -> "sell.status-no-access";
            case "tenant-sharing" -> "sell.status-tenant-sharing";
            default -> null;
        };
        boolean changed = chest.updateAutoSellStatus(key);
        if (changed) {
            plugin.invalidatePlayerPlaceholders(owner.getUniqueId());
        }
        Player player = owner.getPlayer();
        if (key != null && !"sell.status-tenant-sharing".equals(key) && player != null
                && (changed || chest.shouldAlertOwner(System.currentTimeMillis()))) {
            if (changed) {
                chest.shouldAlertOwner(System.currentTimeMillis());
            }
            player.getScheduler().run(plugin, task -> plugin.getMessageService().send(player, key), null);
        }
    }

    private void playSaleSoundOnce(AbstractAetherChest chest) {
        var sound = plugin.getPluginConfig().sounds().autoSell();
        if (!sound.isSilent()) {
            Location location = chest.getPosition().toLocation();
            if (location != null && location.getWorld() != null && location.isChunkLoaded()) {
                sound.playAt(location.getWorld(), location.add(0.5, 0.5, 0.5));
            }
        }
    }

    private static List<SlotItemSnapshot> collectSellCandidates(RegularAetherChest regular) {
        List<SlotItemSnapshot> result = new ArrayList<>();
        int pageCount = regular.getPagesAmount();
        for (int p = 0; p < pageCount; p++) {
            PageContainer container = regular.getContainerAt(p);
            if (container != null) {
                container.collectNonEmptyBukkitSlots(p, result);
            }
        }
        return result;
    }

    public static boolean isSellCandidateAllowed(ChestProfile.SellSpec sell, ItemStack stack) {
        return sell != null && !ItemUtil.isEmpty(stack)
                && (sell.whitelist().isEmpty() || sell.whitelist().matches(stack))
                && !sell.blacklist().matches(stack)
                && ItemComponents.passesSafetyGuards(stack, sell.skipNamedItems(), sell.skipEnchantedItems(),
                        sell.skipLoreItems(), sell.skipCustomItems());
    }
}
