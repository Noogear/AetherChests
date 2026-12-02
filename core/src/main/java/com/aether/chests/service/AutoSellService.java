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
import com.aether.chests.platform.SlotItemSnapshot;
import com.aether.chests.util.ItemUtil;
import com.aether.hook.economy.VaultEconomyBridge;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;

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

    private volatile PriceProvider priceProvider;
    private volatile EconomyDepositProvider depositProvider;

    public AutoSellService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.vaultBinding = vaultEconomy.bindDynamic(plugin, plugin.getSLF4JLogger());
        this.priceProvider = createDefaultPriceProvider();
        this.depositProvider = (owner, method, amount) -> {
            if (amount == null || amount.signum() <= 0 || !vaultEconomy.isAvailable()) {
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
        String sellCommand = plugin.getPluginConfig().settings().sellCommand();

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
                        sell.multiplier(),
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

                boolean deposited = depositProvider.deposit(owner, sell.depositMethod(), finalPrice);
                if (!deposited && !sellCommand.isBlank()) {
                    String storedName = backing.getPlacerName();
                    String playerName = owner.getName() != null
                            ? owner.getName()
                            : (storedName != null && !storedName.isBlank() ? storedName : owner.getUniqueId().toString());
                    String priceStr = finalPrice.stripTrailingZeros().toPlainString();
                    String command = sellCommand
                            .replace("{player-name}", playerName)
                            .replace("{price}", priceStr);
                    plugin.getScheduler().runGlobal(() ->
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
                    deposited = true;
                }

                if (deposited) {
                    plugin.getSellNotifierService().recordSale(backing.getPlacer(), stack, consumed, finalPrice);
                    backing.recordRecentSale(consumed, finalPrice);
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

    private PriceProvider createDefaultPriceProvider() {
        return (owner, itemStack) -> {
            if (ItemUtil.isEmpty(itemStack)) {
                return Optional.empty();
            }
            BigDecimal unitPrice = plugin.getPluginConfig().defaultUnitPrice(itemStack.getType());
            if (unitPrice == null || unitPrice.signum() <= 0) {
                return Optional.empty();
            }
            return Optional.of(unitPrice.multiply(BigDecimal.valueOf(itemStack.getAmount())));
        };
    }
}
