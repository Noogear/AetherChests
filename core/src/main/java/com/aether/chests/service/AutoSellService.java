package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.RegularChest;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.sell.EconomyDepositProvider;
import com.aether.chests.api.sell.PriceProvider;
import com.aether.chests.api.sell.SellChestEvent;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.platform.PageContainer;
import com.aether.hook.permission.PermissionLimitResolver;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import com.aether.chests.platform.SlotItemSnapshot;
import com.aether.chests.util.ItemUtil;
import com.aether.hook.economy.VaultEconomyBridge;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Interface-driven auto-sell pipeline supporting partial stack sales, fallback sell commands,
 * batch hooks, and summarized owner notifications.
 */
public final class AutoSellService {

    private final AetherChestsPlugin plugin;
    private final VaultEconomyBridge vaultEconomy = new VaultEconomyBridge();
    private final AutoCloseable vaultBinding;
    private final PermissionLimitResolver sellMultiplierResolver = new PermissionLimitResolver(3_000L);

    private volatile PriceProvider priceProvider;
    private volatile EconomyDepositProvider depositProvider;

    public AutoSellService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.vaultBinding = vaultEconomy.bindDynamic(plugin, plugin.getSLF4JLogger());
        this.priceProvider = createDefaultPriceProvider();
        this.depositProvider = (owner, method, amount) -> {
            if (amount == null || amount.signum() <= 0 || !plugin.getPluginConfig().hooks().vaultEnabled() || !vaultEconomy.isAvailable()) {
                return false;
            }
            if (method != null && !method.isBlank()
                    && !"DEFAULT".equalsIgnoreCase(method)
                    && !"VAULT".equalsIgnoreCase(method)) {
                return false;
            }
            return vaultEconomy.deposit(owner, amount.doubleValue());
        };
    }

    public void close() {
        try {
            vaultBinding.close();
        } catch (Exception ignored) {
        }
        vaultEconomy.reset();
        sellMultiplierResolver.invalidateAll();
    }

    public void invalidatePlayer(java.util.UUID playerId) {
        sellMultiplierResolver.invalidatePlayer(playerId);
    }

    public void invalidateLimitCache() {
        sellMultiplierResolver.invalidateAll();
    }

    public PriceProvider getPriceProvider() {
        return priceProvider;
    }

    public void setPriceProvider(PriceProvider priceProvider) {
        this.priceProvider = priceProvider;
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
        if (!sell.enabled() || !(backing instanceof RegularAetherChest regular) || !(backing instanceof RegularChest)
                || backing.isRemoved() || backing.isNativeEmpty()) {
            return;
        }
        if (!backing.tryBeginAutoSell()) {
            return;
        }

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
            backing.endAutoSell();
            return;
        }

        priceProvider.beginBatch();
        try {
            for (int i = 0, len = candidates.size(); i < len; i++) {
                SlotItemSnapshot entry = candidates.get(i);
                ItemStack stack = entry.stack();
                if (!isSellCandidateAllowed(sell, stack)) {
                    continue;
                }

                Optional<PriceProvider.SaleQuote> quoteOpt = priceProvider.quoteSell(owner, stack);
                if (quoteOpt.isEmpty()) {
                    continue;
                }
                PriceProvider.SaleQuote quote = quoteOpt.get();
                if (quote.totalPrice() == null || quote.totalPrice().signum() <= 0 || quote.consumedAmount() <= 0) {
                    continue;
                }

                SellChestEvent event = new SellChestEvent(
                        backing,
                        stack.clone(),
                        quote.totalPrice(),
                        effectiveMultiplier,
                        quote.consumedAmount()
                );
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled()) {
                    continue;
                }

                int consumed = Math.min(stack.getAmount(), event.getConsumedAmount());
                BigDecimal finalPrice = event.getFinalPrice();
                if (consumed <= 0 || finalPrice.signum() <= 0) {
                    continue;
                }

                // Atomically deduct under backing chest lock before crediting economy so concurrent Folia links cannot double-sell.
                if (!regular.consumeSlotForSale(entry.pageIndex(), entry.slot(), stack, consumed)) {
                    continue;
                }

                boolean explicitCommand = "COMMAND".equalsIgnoreCase(sell.depositMethod());
                boolean preferCmd = explicitCommand
                        || (plugin.getPluginConfig().hooks().preferSellCommand() && !activeCommand.isBlank());
                boolean deposited = !preferCmd && depositProvider.deposit(owner, sell.depositMethod(), finalPrice);
                if (!deposited && !activeCommand.isBlank()) {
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
                    plugin.getScheduler().runGlobal(() ->
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
                    deposited = true;
                }

                if (deposited) {
                    plugin.getSellNotifierService().recordSale(backing.getPlacer(), stack, consumed, finalPrice);
                    backing.recordRecentSale(consumed, finalPrice);
                    var sellSound = plugin.getPluginConfig().sounds().autoSell();
                    if (!sellSound.isSilent()) {
                        var loc = backing.getPosition().toLocation();
                        if (loc != null && loc.getWorld() != null && loc.isChunkLoaded()) {
                            sellSound.playAt(loc.getWorld(), loc.clone().add(0.5, 0.5, 0.5));
                        }
                    }
                } else {
                    ItemStack rollback = stack.clone();
                    rollback.setAmount(consumed);
                    regular.addItems(rollback);
                }
            }
        } finally {
            priceProvider.endBatch();
            backing.endAutoSell();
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
        if (sell == null || ItemUtil.isEmpty(stack)) {
            return false;
        }
        if (!sell.whitelist().isEmpty() && !sell.whitelist().matches(stack)) {
            return false;
        }
        if (!sell.blacklist().isEmpty() && sell.blacklist().matches(stack)) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                if (sell.skipNamedItems() && (meta.hasCustomName() || meta.hasItemName())) {
                    return false;
                }
                if (sell.skipEnchantedItems()
                        && (meta.hasEnchants() || (meta instanceof EnchantmentStorageMeta storageMeta && storageMeta.hasStoredEnchants()))) {
                    return false;
                }
                if (sell.skipLoreItems() && meta.hasLore()) {
                    return false;
                }
                if (sell.skipCustomItems() && hasCustomItemData(meta)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasCustomItemData(ItemMeta meta) {
        if (meta.hasItemModel() || !meta.getPersistentDataContainer().getKeys().isEmpty()) {
            return true;
        }
        var cmd = meta.getCustomModelDataComponent();
        return !cmd.getFloats().isEmpty()
                || !cmd.getFlags().isEmpty()
                || !cmd.getStrings().isEmpty()
                || !cmd.getColors().isEmpty();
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
