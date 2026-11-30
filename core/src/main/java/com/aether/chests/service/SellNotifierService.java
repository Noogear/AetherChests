package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.common.format.NumberFormatUtil;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Periodically summarizes auto-sell earnings per owner on Folia's scheduler
 * without sending chat spam on every sold stack.
 */
public final class SellNotifierService {

    private final AetherChestsPlugin plugin;
    private final Map<UUID, ConcurrentHashMap<Material, SaleBucket>> pending = new ConcurrentHashMap<>();
    private @Nullable ScheduledTask task;

    public SellNotifierService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() {
        stop();
        long interval = plugin.getPluginConfig().settings().sellNotifyIntervalTicks();
        if (interval <= 0) {
            return;
        }
        this.task = Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                plugin,
                t -> flushOnlinePlayers(),
                interval,
                interval
        );
    }

    public synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.clear();
    }

    public void recordSale(UUID ownerUuid, ItemStack soldStack, int count, BigDecimal earned) {
        if (plugin.getPluginConfig().settings().sellNotifyIntervalTicks() <= 0 || ownerUuid == null || count <= 0) {
            return;
        }
        SaleBucket bucket = pending
                .computeIfAbsent(ownerUuid, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(soldStack.getType(), k -> new SaleBucket());
        bucket.amount.addAndGet(count);
        bucket.revenue.accumulateAndGet(earned, BigDecimal::add);
    }

    private void flushOnlinePlayers() {
        if (pending.isEmpty()) {
            return;
        }
        boolean detailed = plugin.getPluginConfig().settings().detailedSellNotifier();
        boolean compact = plugin.getPluginConfig().settings().compactNumberFormat();

        for (Map.Entry<UUID, ConcurrentHashMap<Material, SaleBucket>> entry : pending.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                continue;
            }
            ConcurrentHashMap<Material, SaleBucket> map = pending.remove(entry.getKey());
            if (map == null || map.isEmpty()) {
                continue;
            }
            player.getScheduler().run(plugin, t -> {
                if (!player.isOnline()) {
                    return;
                }
                plugin.getMessageService().send(player, "sell-notify-header");
                BigDecimal total = BigDecimal.ZERO;
                for (Map.Entry<Material, SaleBucket> itemEntry : map.entrySet()) {
                    int qty = itemEntry.getValue().amount.get();
                    BigDecimal money = itemEntry.getValue().revenue.get();
                    total = total.add(money);
                    if (detailed) {
                        plugin.getMessageService().send(
                                player,
                                "sell-notify-line",
                                Placeholder.unparsed("amount", String.valueOf(qty)),
                                Placeholder.component("item", Component.translatable(itemEntry.getKey().translationKey())),
                                Placeholder.unparsed("price", NumberFormatUtil.formatMoney(money, compact))
                        );
                    }
                }
                plugin.getMessageService().send(
                        player,
                        "sell-notify-footer",
                        Placeholder.unparsed("total", NumberFormatUtil.formatMoney(total, compact))
                );
            }, null);
        }
    }

    private static final class SaleBucket {
        final AtomicInteger amount = new AtomicInteger();
        final AtomicReference<BigDecimal> revenue = new AtomicReference<>(BigDecimal.ZERO);
    }
}
