package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.notify.BatchedNotifierService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * Periodically summarizes auto-sell earnings per owner via AetherLib's {@link BatchedNotifierService}.
 */
public final class SellNotifierService {

    private final AetherChestsPlugin plugin;
    private final BatchedNotifierService delegate;

    public SellNotifierService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.delegate = new BatchedNotifierService(plugin, this::deliverSummary);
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
        String key = soldStack != null ? soldStack.getType().name() : Material.STONE.name();
        double rev = earned != null ? earned.doubleValue() : 0.0;
        delegate.record(ownerUuid, key, count, rev);
    }

    private void deliverSummary(Player player, BatchedNotifierService.Summary summary) {
        boolean detailed = plugin.getPluginConfig().settings().detailedSellNotifier();
        boolean compact = plugin.getPluginConfig().settings().compactNumberFormat();
        plugin.getScheduler().runHereOrForEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            plugin.getMessageService().send(player, "sell.header");
            if (detailed) {
                for (Map.Entry<String, Long> itemEntry : summary.itemCounts().entrySet()) {
                    Material mat = Material.matchMaterial(itemEntry.getKey());
                    String transKey = mat != null ? mat.translationKey() : itemEntry.getKey();
                    double itemMoney = summary.itemRevenues().getOrDefault(itemEntry.getKey(), 0.0);
                    plugin.getMessageService().send(
                            player,
                            "sell.line",
                            Placeholder.unparsed("amount", String.valueOf(itemEntry.getValue())),
                            Placeholder.component("item", Component.translatable(transKey)),
                            Placeholder.unparsed("price", NumberFormatUtil.formatMoney(BigDecimal.valueOf(itemMoney), compact))
                    );
                }
            }
            plugin.getMessageService().send(
                    player,
                    "sell.footer",
                    Placeholder.unparsed("total", NumberFormatUtil.formatMoney(BigDecimal.valueOf(summary.revenue()), compact))
            );
        }, null);
    }
}
