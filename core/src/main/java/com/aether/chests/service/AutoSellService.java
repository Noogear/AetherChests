package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.sell.EconomyDepositProvider;
import com.aether.chests.api.sell.PriceProvider;
import com.aether.chests.api.sell.SellChestEvent;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SlotItemSnapshot;
import com.aether.chests.util.ItemUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.economy.AetherEconomySPI;
import com.aether.economy.AetherPricingService;
import com.aether.hook.economy.VaultEconomyBridge;
import com.aether.hook.permission.PermissionLimitResolver;
import com.aether.loop.GroupBackoffScheduler;
import com.aether.runtime.spatial.BlockPos;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemComponents;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Interface-driven auto-sell pipeline implementing Plan 2 P6–P8:
 * <ul>
 *   <li><b>P6</b>: Two-phase coalesced batch sale pipeline (1 {@link AetherPricingService#quoteBatch},
 *       1 {@code reserveDeposit}/{@code commitDeposit}, 1 sound, 1 ActionBar receipt).</li>
 *   <li><b>P7</b>: Zero-copy Paper {@link DataComponentTypes} metadata safety filter without cloning {@link ItemMeta}.</li>
 *   <li><b>P8</b>: {@code contentRevision} O(1) skip for unchanged unsellable chests + {@link TickWheel}
 *       exponential backoff ({@code 2s -> 10s -> 60s}) with instant wake on {@code IslandBankSpaceFreedEvent}.</li>
 * </ul>
 */
public final class AutoSellService {

    private final AetherChestsPlugin plugin;
    private final VaultEconomyBridge vaultEconomy = new VaultEconomyBridge();
    private final AutoCloseable vaultBinding;
    private final Set<BlockPos> recoveryLocks = ConcurrentHashMap.newKeySet();
    private final PermissionLimitResolver sellMultiplierResolver = new PermissionLimitResolver(3_000L);
    private final AtomicLong priceEpoch = new AtomicLong(1L);

    private record PausedSale(UUID ownerId, AbstractAetherChest anchor) {}
    private final GroupBackoffScheduler<BlockPos, UUID, PausedSale> pausedSales = new GroupBackoffScheduler<>();
    private volatile @Nullable ScheduledTask backoffTicker;

    private volatile PriceProvider priceProvider;
    private final EconomyDepositProvider vaultDepositProvider = (owner, method, amount) -> depositVault(owner, method, amount, null);
    private volatile EconomyDepositProvider depositProvider = vaultDepositProvider;

    public AutoSellService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.vaultBinding = vaultEconomy.bindDynamic(plugin, plugin.getSLF4JLogger());
        this.priceProvider = createDefaultPriceProvider();
        var recovery = plugin.getDataPath().resolve("sale-recovery");
        if (java.nio.file.Files.isDirectory(recovery)) {
            try (var files = java.nio.file.Files.list(recovery)) {
                for (var file : files.filter(path -> path.getFileName().toString().endsWith(".yml")).toList()) {
                    var record = new org.bukkit.configuration.file.YamlConfiguration();
                    record.load(file.toFile());
                    String position = record.getString("position");
                    if (position != null) recoveryLocks.add(BlockPos.deserialize(position));
                }
            } catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException failure) {
                throw new IllegalStateException("Unable to read unsettled chest sales from " + recovery, failure);
            }
        }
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

    private boolean depositVault(OfflinePlayer owner, String method, BigDecimal amount, @Nullable AbstractAetherChest chest) {
        if (amount == null || amount.signum() <= 0 || !plugin.getPluginConfig().hooks().vaultEnabled() || !vaultEconomy.isAvailable()) {
            return false;
        }
        if (method != null && !method.isBlank() && !"DEFAULT".equalsIgnoreCase(method) && !"VAULT".equalsIgnoreCase(method)) {
            return false;
        }
        return vaultEconomy.deposit(owner, amount.doubleValue());
    }

    public void close() {
        if (backoffTicker != null) {
            backoffTicker.cancel();
            backoffTicker = null;
        }
        try {
            vaultBinding.close();
        } catch (Exception ignored) {
        }
        pausedSales.clear();
        vaultEconomy.reset();
        sellMultiplierResolver.invalidateAll();
    }

    public void invalidatePlayer(UUID playerId) {
        sellMultiplierResolver.invalidatePlayer(playerId);
    }

    public void invalidateLimitCache() {
        sellMultiplierResolver.invalidateAll();
        priceEpoch.incrementAndGet();
    }

    public long priceEpoch() {
        return priceEpoch.get() + CustomItemRegistry.epoch();
    }

    public int pausedCount() {
        return pausedSales.pendingCount() + recoveryLocks.size();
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
        for (AbstractAetherChest chest : plugin.getChestManager().getOwnerActiveChests(ownerId)) {
            if (!chest.isRemoved() && recoveryLocks.contains(chest.getPosition())) {
                count++;
            }
        }
        return count;
    }

    public PriceProvider getPriceProvider() {
        return priceProvider;
    }

    public void setPriceProvider(PriceProvider priceProvider) {
        this.priceProvider = priceProvider;
        priceEpoch.incrementAndGet();
    }

    public EconomyDepositProvider getDepositProvider() {
        return depositProvider;
    }

    public void setDepositProvider(EconomyDepositProvider depositProvider) {
        this.depositProvider = depositProvider;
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
        // P8: O(1) zero-scan fast skip when chest contents and price table are unchanged since last unsellable scan
        if (backing.isUnchangedUnsellable(currentEpoch)) {
            return;
        }
        if (recoveryLocks.contains(backing.getPosition()) || !backing.tryBeginAutoSell()) {
            return;
        }

        long snapshotRevision = backing.contentRevision();
        OfflinePlayer owner = Bukkit.getOfflinePlayer(backing.getPlacer());
        if (sell.onlineOnly() && !owner.isOnline()) {
            backing.endAutoSell();
            return;
        }
        String sellCommand = plugin.getPluginConfig().settings().sellCommand();
        String profileCommand = sell.command();
        String activeCommand = (profileCommand != null && !profileCommand.isBlank()) ? profileCommand : sellCommand;
        double effectiveMultiplier = sell.multiplier();
        Player onlineOwner = owner.getPlayer();
        if (onlineOwner != null && owner.isOnline()) {
            double permMult = sellMultiplierResolver.resolveMaxDoubleLimit(
                    onlineOwner,
                    "aetherchests",
                    "aetherchests.sell.multiplier.bypass",
                    "aetherchests.sell.multiplier.",
                    null,
                    1.0
            );
            if (permMult > 0.0) {
                effectiveMultiplier *= permMult;
            }
        } else {
            effectiveMultiplier *= sell.offlineMultiplier();
        }

        List<SlotItemSnapshot> candidates = collectSellCandidates(regular);
        if (candidates.isEmpty()) {
            backing.markUnsellableSnapshot(snapshotRevision, currentEpoch);
            backing.endAutoSell();
            return;
        }

        if (Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
            processRoutedSale(chest, regular, owner, sell, effectiveMultiplier, candidates, snapshotRevision, currentEpoch);
            return;
        }

        processStandaloneBatchSale(regular, profile, owner, sell, effectiveMultiplier, activeCommand, candidates, snapshotRevision, currentEpoch);
    }

    private void processStandaloneBatchSale(
            RegularAetherChest regular,
            ChestProfile profile,
            OfflinePlayer owner,
            ChestProfile.SellSpec sell,
            double effectiveMultiplier,
            String activeCommand,
            List<SlotItemSnapshot> candidates,
            long snapshotRevision,
            long currentEpoch
    ) {
        PriceProvider providerPrices = priceProvider;
        boolean explicitCommand = "COMMAND".equalsIgnoreCase(sell.depositMethod());
        boolean preferCmd = explicitCommand
                || (plugin.getPluginConfig().hooks().preferSellCommand() && !activeCommand.isBlank());
        List<QuotedSale> quotedBatch = new ArrayList<>();
        providerPrices.beginBatch();
        try {
            for (SlotItemSnapshot entry : candidates) {
                QuotedSale quote = quoteSale(providerPrices, owner, regular, sell, effectiveMultiplier, entry);
                if (quote != null) {
                    quotedBatch.add(quote);
                }
            }
        } finally {
            providerPrices.endBatch();
        }

        if (quotedBatch.isEmpty()) {
            regular.markUnsellableSnapshot(snapshotRevision, currentEpoch);
            regular.endAutoSell();
            return;
        }

        try {
            if (!preferCmd) {
                // P6: Coalesced single deposit + single sound for Vault / custom EconomyDepositProvider
                List<QuotedSale> taken = new ArrayList<>(quotedBatch.size());
                BigDecimal totalBatchPrice = BigDecimal.ZERO;
                for (QuotedSale quote : quotedBatch) {
                    SlotItemSnapshot entry = quote.slot();
                    if (regular.consumeSlotForSale(entry.pageIndex(), entry.slot(), entry.stack(), quote.quantity())) {
                        taken.add(quote);
                        totalBatchPrice = totalBatchPrice.add(quote.price());
                    }
                }
                if (taken.isEmpty()) {
                    return;
                }
                EconomyDepositProvider provider = depositProvider;
                boolean deposited = provider == vaultDepositProvider
                        ? depositVault(owner, sell.depositMethod(), totalBatchPrice, regular)
                        : provider.deposit(owner, sell.depositMethod(), totalBatchPrice);
                if (deposited) {
                    for (QuotedSale quote : taken) {
                        recordSaleMetrics(regular, quote.slot().stack(), quote.quantity(), quote.price());
                    }
                    playSaleSoundOnce(regular);
                    plugin.invalidatePlayerPlaceholders(owner.getUniqueId());
                } else if (!activeCommand.isBlank()) {
                    for (QuotedSale quote : taken) {
                        dispatchSellCommand(regular, profile, owner, activeCommand, quote.slot().stack(), quote.quantity(), quote.price());
                        recordSaleMetrics(regular, quote.slot().stack(), quote.quantity(), quote.price());
                    }
                    playSaleSoundOnce(regular);
                    plugin.invalidatePlayerPlaceholders(owner.getUniqueId());
                } else {
                    for (QuotedSale quote : taken) {
                        ItemStack rollback = quote.slot().stack().clone();
                        rollback.setAmount(quote.quantity());
                        regular.addItems(rollback);
                    }
                }
            } else {
                boolean anySold = false;
                for (QuotedSale quote : quotedBatch) {
                    SlotItemSnapshot entry = quote.slot();
                    if (!regular.consumeSlotForSale(entry.pageIndex(), entry.slot(), entry.stack(), quote.quantity())) {
                        continue;
                    }
                    dispatchSellCommand(regular, profile, owner, activeCommand, entry.stack(), quote.quantity(), quote.price());
                    recordSaleMetrics(regular, entry.stack(), quote.quantity(), quote.price());
                    anySold = true;
                }
                if (anySold) {
                    playSaleSoundOnce(regular);
                    plugin.invalidatePlayerPlaceholders(owner.getUniqueId());
                }
            }
        } finally {
            regular.endAutoSell();
        }
    }

    private void dispatchSellCommand(
            RegularAetherChest backing,
            ChestProfile profile,
            OfflinePlayer owner,
            String activeCommand,
            ItemStack stack,
            int consumed,
            BigDecimal finalPrice
    ) {
        String storedName = backing.getPlacerName();
        String playerName = owner.getName() != null
                ? owner.getName()
                : (storedName != null && !storedName.isBlank() ? storedName : owner.getUniqueId().toString());
        String priceStr = finalPrice.stripTrailingZeros().toPlainString();
        String command = activeCommand
                .replace("{player-name}", playerName)
                .replace("{player-uuid}", owner.getUniqueId().toString())
                .replace("{price}", priceStr)
                .replace("{item}", stack.getType().name())
                .replace("{amount}", String.valueOf(consumed))
                .replace("{chest-id}", profile.id())
                .replace("{world}", backing.getPosition().world())
                .replace("{x}", String.valueOf(backing.getPosition().x()))
                .replace("{y}", String.valueOf(backing.getPosition().y()))
                .replace("{z}", String.valueOf(backing.getPosition().z()));
        plugin.getScheduler().runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
    }

    private record QuotedSale(SlotItemSnapshot slot, int quantity, BigDecimal price) {}

    private static @Nullable QuotedSale quoteSale(
            PriceProvider provider,
            OfflinePlayer owner,
            AbstractAetherChest chest,
            ChestProfile.SellSpec sell,
            double multiplier,
            SlotItemSnapshot slot
    ) {
        ItemStack stack = slot.stack();
        if (!isSellCandidateAllowed(sell, stack)) return null;
        var quote = provider.quoteSell(owner, stack).orElse(null);
        if (quote == null || quote.totalPrice() == null || quote.totalPrice().signum() <= 0 || quote.consumedAmount() <= 0) {
            return null;
        }
        return fireSellEvent(chest, slot, quote.totalPrice(), multiplier, quote.consumedAmount());
    }

    private static @Nullable QuotedSale fireSellEvent(
            AbstractAetherChest chest,
            SlotItemSnapshot slot,
            BigDecimal baseTotal,
            double multiplier,
            int proposedConsumed
    ) {
        ItemStack stack = slot.stack();
        var event = new SellChestEvent(chest, stack.clone(), baseTotal, multiplier, proposedConsumed);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return null;
        int consumed = Math.min(stack.getAmount(), event.getConsumedAmount());
        BigDecimal price = event.getFinalPrice();
        return consumed > 0 && price.signum() > 0 ? new QuotedSale(slot, consumed, price) : null;
    }

    private void processRoutedSale(
            AbstractAetherChest anchor,
            RegularAetherChest chest,
            OfflinePlayer owner,
            ChestProfile.SellSpec sell,
            double multiplier,
            List<SlotItemSnapshot> slots,
            long snapshotRevision,
            long currentEpoch
    ) {
        clearPausedSale(chest.getPosition());
        var economy = Bukkit.getServicesManager().load(AetherEconomySPI.class);
        var location = chest.getPosition().toLocation();
        if (economy == null || location == null) {
            chest.endAutoSell();
            return;
        }
        var prices = Bukkit.getServicesManager().load(AetherPricingService.class);
        if (prices == null) {
            chest.endAutoSell();
            return;
        }

        // P6 + P7: Single-pass zero-copy filter + single AetherPricingService.quoteBatch call
        List<SlotItemSnapshot> allowedSlots = new ArrayList<>(slots.size());
        List<AetherPricingService.BatchItem> batchItems = new ArrayList<>(slots.size());
        for (SlotItemSnapshot slot : slots) {
            ItemStack stack = slot.stack();
            if (isSellCandidateAllowed(sell, stack)) {
                int idx = allowedSlots.size();
                allowedSlots.add(slot);
                batchItems.add(new AetherPricingService.BatchItem(idx, stack, stack.getAmount()));
            }
        }
        if (batchItems.isEmpty()) {
            chest.markUnsellableSnapshot(snapshotRevision, currentEpoch);
            chest.endAutoSell();
            return;
        }

        List<QuotedSale> quotes = new ArrayList<>(allowedSlots.size());
        long estimate = 0L;
        try {
            AetherPricingService.BatchQuote batchQuote = prices.quoteBatch(batchItems, owner, 0.0, List.of());
            for (AetherPricingService.BatchLine line : batchQuote.lines()) {
                if (line.netTotalScaled() <= 0L || line.slot() < 0 || line.slot() >= allowedSlots.size()) {
                    continue;
                }
                SlotItemSnapshot slot = allowedSlots.get(line.slot());
                BigDecimal baseTotal = BigDecimal.valueOf(line.netTotalScaled(), 2);
                QuotedSale quote = fireSellEvent(chest, slot, baseTotal, multiplier, line.quantity());
                if (quote == null) {
                    continue;
                }
                long price = scaled(quote.price());
                if (price <= 0L || price > Long.MAX_VALUE - estimate) {
                    continue;
                }
                estimate += price;
                quotes.add(quote);
            }
        } catch (RuntimeException failure) {
            chest.endAutoSell();
            throw failure;
        }

        if (estimate == 0L || quotes.isEmpty()) {
            chest.markUnsellableSnapshot(snapshotRevision, currentEpoch);
            chest.endAutoSell();
            return;
        }

        var position = anchor.getPosition();
        var context = new AetherEconomySPI.TxContext(UUID.randomUUID(), "AetherChests",
                AetherEconomySPI.TxCategory.MACHINE_SALE, owner.getUniqueId(), null, null,
                new AetherEconomySPI.AnchorLocation(position.world(), position.x(), position.y(), position.z()),
                AetherEconomySPI.FundingPolicy.TREASURY_FIRST, false, false, "");
        economy.reserveDeposit(context, estimate, Duration.ofSeconds(10)).whenComplete((reservation, failure) -> {
            if (failure != null || !reservation.ok()) {
                if (failure != null) {
                    plugin.getSLF4JLogger().error("Could not reserve chest sale {}", context.txId(), failure);
                } else {
                    updateStatus(chest, owner, reservation.errorCode());
                    if ("bank-cap-reached".equals(reservation.errorCode()) || "machine-no-access".equals(reservation.errorCode())) {
                        UUID islandId = reservation.preview() != null ? reservation.preview().islandId() : null;
                        schedulePausedRetry(chest, anchor, islandId, owner.getUniqueId());
                    }
                }
                chest.endAutoSell();
                return;
            }
            plugin.getScheduler().runAtLocation(location, () -> {
                if (!location.isChunkLoaded() || chest.isRemoved() || chest.isPendingDestroy()
                        || anchor.isRemoved() || anchor.resolveBackingChest() != chest) {
                    economy.cancelReservation(reservation.token(), "chest-unavailable");
                    chest.endAutoSell();
                    return;
                }
                List<QuotedSale> taken = new ArrayList<>(quotes.size());
                long actual = 0L;
                for (QuotedSale quote : quotes) {
                    var slot = quote.slot();
                    if (chest.consumeSlotForSale(slot.pageIndex(), slot.slot(), slot.stack(), quote.quantity())) {
                        taken.add(quote);
                        actual += scaled(quote.price());
                    }
                }
                if (actual == 0L) {
                    economy.cancelReservation(reservation.token(), "items-changed");
                    chest.endAutoSell();
                    return;
                }
                economy.commitDeposit(reservation.token(), actual).whenComplete((receipt, error) ->
                        plugin.getScheduler().runAtLocation(location, () -> {
                            try {
                                if (error == null && receipt.success()) {
                                    var allocation = receipt.allocation();
                                    updateStatus(chest, owner, allocation.rentDeltaScaled() > 0L ? "tenant-sharing" : null);
                                    for (QuotedSale quote : taken) {
                                        recordSaleMetrics(chest, quote.slot().stack(), quote.quantity(), quote.price());
                                    }
                                    playSaleSoundOnce(chest);
                                    plugin.invalidatePlayerPlaceholders(owner.getUniqueId());
                                    Player online = owner.getPlayer();
                                    if (online != null) {
                                        online.getScheduler().run(plugin, task ->
                                                online.sendActionBar(plugin.getMessageService().render(online.locale(),
                                                        allocation.rentDeltaScaled() > 0 ? "sell.receipt-with-rent" : "sell.receipt",
                                                        MessageBundle.unparsed("treasury", BigDecimal.valueOf(allocation.treasuryDeltaScaled(), 2).toPlainString()),
                                                        MessageBundle.unparsed("wallet", BigDecimal.valueOf(allocation.walletDeltaScaled(), 2).toPlainString()),
                                                        MessageBundle.unparsed("rent", BigDecimal.valueOf(allocation.rentDeltaScaled(), 2).toPlainString()))), null);
                                    }
                                } else if (error != null || "settlement-unknown".equals(receipt.errorCode())) {
                                    recordUncertainSale(context.txId(), chest, taken);
                                } else {
                                    updateStatus(chest, owner, receipt.errorCode());
                                    for (QuotedSale quote : taken) {
                                        ItemStack stack = quote.slot().stack().clone();
                                        stack.setAmount(quote.quantity());
                                        var leftovers = chest.addItems(stack);
                                        for (ItemStack item : leftovers.values()) {
                                            location.getWorld().dropItemNaturally(location, item);
                                        }
                                    }
                                }
                            } finally {
                                chest.endAutoSell();
                            }
                        }));
            });
        });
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
        var location = anchor.getPosition().toLocation();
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

    private void recordUncertainSale(UUID id, RegularAetherChest chest, List<QuotedSale> taken) {
        var record = new org.bukkit.configuration.file.YamlConfiguration();
        var path = plugin.getDataPath().resolve("sale-recovery").resolve(id + ".yml");
        recoveryLocks.add(chest.getPosition());
        chest.updateAutoSellStatus("sell.status-review-locked");
        plugin.invalidatePlayerPlaceholders(chest.getPlacer());
        record.set("transaction", id.toString());
        record.set("position", chest.getPosition().serialize());
        record.set("owner", chest.getPlacer().toString());
        record.set("items", taken.stream().map(quote -> {
            var item = quote.slot().stack().clone();
            item.setAmount(quote.quantity());
            return item;
        }).toList());
        try {
            java.nio.file.Files.createDirectories(path.getParent());
            record.save(path.toFile());
            plugin.getSLF4JLogger().error("Chest sale {} needs reconciliation. Items are held in {}", id, path);
        } catch (java.io.IOException failure) {
            plugin.getSLF4JLogger().error("Chest sale {} recovery file could not be saved. Recovery record in memory: {}",
                    id, record.saveToString(), failure);
        }
    }

    public void bankSpaceFreed(UUID island) {
        pausedSales.wakeGroup(island, (id, sale) -> {
            plugin.invalidatePlayerPlaceholders(sale.ownerId());
            AbstractAetherChest anchor = sale.anchor();
            var location = anchor.getPosition().toLocation();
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

    private void recordSaleMetrics(AbstractAetherChest chest, ItemStack item, int consumed, BigDecimal price) {
        plugin.getSellNotifierService().recordSale(chest.getPlacer(), item, consumed, price);
        chest.recordRecentSale(consumed, price);
    }

    private void playSaleSoundOnce(AbstractAetherChest chest) {
        var sound = plugin.getPluginConfig().sounds().autoSell();
        if (!sound.isSilent()) {
            var location = chest.getPosition().toLocation();
            if (location != null && location.getWorld() != null && location.isChunkLoaded()) {
                sound.playAt(location.getWorld(), location.add(0.5, 0.5, 0.5));
            }
        }
    }

    private static long scaled(BigDecimal price) {
        try {
            return price.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException overflow) {
            return 0L;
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

    private PriceProvider createDefaultPriceProvider() {
        return (owner, itemStack) -> {
            if (ItemUtil.isEmpty(itemStack)) {
                return Optional.empty();
            }
            BigDecimal unitPrice = plugin.getPluginConfig().defaultUnitPrice(itemStack);
            if (unitPrice == null || unitPrice.signum() <= 0) {
                return Optional.empty();
            }
            return Optional.of(unitPrice.multiply(BigDecimal.valueOf(itemStack.getAmount())));
        };
    }
}
