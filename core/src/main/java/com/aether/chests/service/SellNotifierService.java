package com.aether.chests.service;

import com.aether.runtime.PaperMaterials;
import com.aether.chests.AetherChestsPlugin;
import com.aether.common.format.NumberFormatUtil;
import com.aether.runtime.notify.BatchedPlayerNotifier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Periodically summarizes auto-sell earnings per owner via AetherLib's {@link BatchedPlayerNotifier}.
 */
public final class SellNotifierService {

    private final AetherChestsPlugin plugin;
    private final BatchedPlayerNotifier<SaleAccumulator> delegate;
    private final Set<UUID> mutedPlayers = ConcurrentHashMap.newKeySet();

    public SellNotifierService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.delegate = new BatchedPlayerNotifier<>(
                plugin,
                SaleAccumulator::new,
                acc -> acc.hasSales() && acc.revenue >= plugin.getPluginConfig().settings().minSellNotifyAmount(),
                this::deliverSummary
        );
    }

    public boolean toggleNotify(UUID playerId) {
        if (playerId == null) {
            return true;
        }
        if (mutedPlayers.remove(playerId)) {
            return true;
        }
        mutedPlayers.add(playerId);
        return false;
    }

    public boolean isMuted(@Nullable UUID playerId) {
        return playerId != null && mutedPlayers.contains(playerId);
    }

    public synchronized void start() {
        long interval = plugin.getPluginConfig().settings().sellNotifyIntervalTicks();
        delegate.start(interval);
    }

    public synchronized void stop() {
        delegate.stop();
    }

    public void recordSale(UUID ownerUuid, ItemStack soldStack, int count, BigDecimal earned) {
        if (plugin.getPluginConfig().settings().sellNotifyIntervalTicks() <= 0 || ownerUuid == null || count <= 0) {
            return;
        }
        if (isMuted(ownerUuid)) {
            return;
        }
        String key = soldStack != null ? soldStack.getType().name() : Material.STONE.name();
        double rev = earned != null ? earned.doubleValue() : 0.0;
        delegate.accumulate(ownerUuid, acc -> acc.add(key, count, rev));
    }

    private void deliverSummary(Player player, SaleAccumulator summary) {
        if (isMuted(player.getUniqueId())) {
            return;
        }
        boolean detailed = plugin.getPluginConfig().settings().detailedSellNotifier();
        int maxLines = Math.max(1, plugin.getPluginConfig().settings().maxSellNotifyLines());
        Map<String, Long> itemCounts;
        Map<String, Double> itemRevenues;
        double totalRevenue;
        synchronized (summary) {
            itemCounts = new LinkedHashMap<>(summary.itemCounts);
            itemRevenues = new LinkedHashMap<>(summary.itemRevenues);
            totalRevenue = summary.revenue;
        }
        plugin.getScheduler().runHereOrForEntity(player, () -> {
            if (!player.isOnline() || isMuted(player.getUniqueId())) {
                return;
            }
            plugin.getMessageService().send(player, "sell.header");
            if (detailed) {
                int emitted = 0;
                for (Map.Entry<String, Long> itemEntry : itemCounts.entrySet()) {
                    if (emitted >= maxLines) {
                        break;
                    }
                    emitted++;
                    Material mat = PaperMaterials.find(itemEntry.getKey());
                    String transKey = mat != null ? mat.translationKey() : itemEntry.getKey();
                    double itemMoney = itemRevenues.getOrDefault(itemEntry.getKey(), 0.0);
                    plugin.getMessageService().send(
                            player,
                            "sell.line",
                            Placeholder.unparsed("amount", String.valueOf(itemEntry.getValue())),
                            Placeholder.component("item", Component.translatable(transKey)),
                            Placeholder.unparsed("price", plugin.getPluginConfig().formatCurrency(BigDecimal.valueOf(itemMoney)))
                    );
                }
            }
            plugin.getMessageService().send(
                    player,
                    "sell.footer",
                    Placeholder.unparsed("total", plugin.getPluginConfig().formatCurrency(BigDecimal.valueOf(totalRevenue)))
            );
        }, null);
    }

    private static final class SaleAccumulator {
        long items;
        double revenue;
        final Map<String, Long> itemCounts = new LinkedHashMap<>();
        final Map<String, Double> itemRevenues = new LinkedHashMap<>();

        synchronized void add(String itemKey, long count, double money) {
            items += count;
            revenue += money;
            itemCounts.merge(itemKey, count, Long::sum);
            itemRevenues.merge(itemKey, money, Double::sum);
        }

        synchronized boolean hasSales() {
            return items > 0L;
        }
    }
}
