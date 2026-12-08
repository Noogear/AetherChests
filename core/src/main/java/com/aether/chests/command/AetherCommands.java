package com.aether.chests.command;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.util.ItemUtil;
import com.aether.command.CommandContext;
import com.aether.command.Reply;
import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Command;
import com.aether.command.annotation.Perm;
import com.aether.command.annotation.Sub;
import com.aether.command.argument.ArgumentTypeAdapter;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.text.TagArgs;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Declarative {@code aether-command} v2 command tree under {@code /aetherchests} ({@code /ac})
 * with strongly-typed {@link ChestProfile} argument resolution, colored Tooltip tab-completion,
 * auto-aggregated root permissions, and interactive paginated {@code /ac help}.
 */
@Command(name = "${cmd.primary}", aliases = {"${cmd.aliases}"}, desc = "${cmd.desc}", autoHelp = true)
public final class AetherCommands {

    private final AetherChestsPlugin plugin;

    public AetherCommands(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public void registerInto(com.aether.command.AetherCommands commands) {
        var cmdCfg = plugin.getPluginConfig().commands();
        commands.property("cmd.primary", cmdCfg.primary())
                .listProperty("cmd.aliases", cmdCfg.aliases())
                .property("cmd.desc", cmdCfg.description());

        commands.types().register(
                ChestProfile.class,
                ArgumentTypeAdapter.wordBuilder(ChestProfile.class)
                        .parse(id -> plugin.getPluginConfig().profile(id))
                        .suggestItems(ctx -> plugin.getPluginConfig().profileSuggestions())
                        .onInvalidKey("common.invalid-chest", "chest")
                        .build()
        );
        commands.register("core", this);
    }

    @Sub(value = "give <target> <chest> [amount]", category = "admin", desc = "command.desc.give")
    @Perm("aetherchests.give")
    public Reply give(
            CommandSender sender,
            Player target,
            ChestProfile chest,
            @Arg(def = "-1", min = 1, max = 2304) int amount
    ) {
        int maxGive = plugin.getPluginConfig().commands().maxGiveAmount();
        int effectiveAmount = amount > 0
                ? Math.min(amount, maxGive)
                : Math.min(chest.carrier().defaultItemAmount(), maxGive);
        ItemStack item = plugin.getChestManager().createChestItem(chest, effectiveAmount);
        plugin.getScheduler().runHereOrForEntity(target, () -> ItemUtil.dropOrCollect(
                target,
                List.of(item),
                true,
                target.getLocation(),
                plugin.getStackerProvider()
        ), null);

        TagResolver placeholders = TagArgs.of(
                "player", target.getName(),
                "amount", effectiveAmount,
                "name", chest.displayName()
        );
        plugin.getMessageService().send(target, "chest.give-receiver", placeholders);
        return Reply.of("chest.give-sender", placeholders);
    }

    @Sub(value = "info <chest>", category = "inspect", desc = "command.desc.info")
    @Perm("aetherchests.info")
    public void info(CommandContext ctx, @Arg("chest") ChestProfile profile) {
        Locale locale = ctx.locale();
        ctx.sendKey("info.header", "id", profile.id());
        String enabledLbl = raw(locale, "common.enabled");
        String disabledLbl = raw(locale, "common.disabled");
        String inheritLbl = raw(locale, "info.value-inherit-parent");
        sendInfoLine(ctx, raw(locale, "info.label-type"), localizedChestType(locale, profile.chestType()));
        String handDesc = profile.carrier().craftEngineItemId() != null
                ? "CE:" + profile.carrier().craftEngineItemId()
                : profile.carrier().itemMaterial().name();
        String blockDesc = profile.carrier().craftEngineBlockId() != null
                ? "CE:" + profile.carrier().craftEngineBlockId()
                : profile.carrier().blockMaterial().name();
        sendInfoLine(ctx, raw(locale, "info.label-hand-item"), handDesc);
        if (profile.chestType() == ChestType.LINKED_CHEST) {
            sendInfoLine(ctx, raw(locale, "info.label-inherit-parent-item"),
                    profile.carrier().inheritParentItem() ? enabledLbl : disabledLbl);
            sendInfoLine(ctx, raw(locale, "info.label-override-parent-block"),
                    profile.carrier().overrideParentBlock() ? blockDesc : inheritLbl);
            sendInfoLine(ctx, raw(locale, "info.label-override-parent-particles"),
                    profile.visuals().overrideParentParticles()
                            ? enabledLbl + " (" + profile.visuals().idleParticles().size() + ")" : inheritLbl);
            ctx.sendKey("info.footer");
            return;
        }
        sendInfoLine(ctx, raw(locale, "info.label-block"), blockDesc);
        sendInfoLine(ctx, raw(locale, "info.label-slots"), String.valueOf(profile.storage().defaultSize()));
        ChestProfile.SuctionSpec suction = profile.suction();
        String suctionDesc;
        if (!suction.enabled()) {
            suctionDesc = disabledLbl;
        } else if (suction.chunk()) {
            suctionDesc = raw(locale, "info.value-suction-chunk") + " (Y±" + suction.rangeY() + ")";
        } else if (suction.rangeX() == suction.rangeY() && suction.rangeY() == suction.rangeZ()) {
            suctionDesc = raw(locale, "info.value-suction-radius") + " " + suction.rangeX();
        } else {
            suctionDesc = "X±" + suction.rangeX() + " Y±" + suction.rangeY() + " Z±" + suction.rangeZ();
        }
        sendInfoLine(ctx, raw(locale, "info.label-suction"), suctionDesc);
        sendInfoLine(ctx, raw(locale, "info.label-particles"), String.valueOf(profile.visuals().idleParticles().size()));
        sendInfoLine(ctx, raw(locale, "info.label-hologram"), profile.visuals().hologram().enabled() ? enabledLbl : disabledLbl);
        sendInfoLine(ctx, raw(locale, "info.label-sell"),
                profile.sell().enabled() ? enabledLbl + " (x" + profile.sell().multiplier() + ")" : disabledLbl);
        sendInfoLine(ctx, raw(locale, "info.label-auto-collect"),
                profile.interaction().autoCollect() ? enabledLbl : disabledLbl);
        ctx.sendKey("info.footer");
    }

    @Sub(value = "list", category = "inspect", desc = "command.desc.list")
    @Perm("aetherchests.list")
    public void list(CommandContext ctx) {
        Collection<ChestProfile> profiles = plugin.getPluginConfig().allProfiles();
        ctx.sendKey("list.header", "count", profiles.size());
        for (ChestProfile profile : profiles) {
            ctx.sendKey("list.entry",
                    "id", profile.id(),
                    "type", localizedChestType(ctx.locale(), profile.chestType()),
                    "display", profile.displayName());
        }
    }

    @Sub(value = "reload", category = "admin", desc = "command.desc.reload")
    @Perm("aetherchests.reload")
    public Reply reload(CommandSender sender) {
        var msgResult = plugin.getMessageService().reload();
        PaperDiagnostics.flush(msgResult.diagnostics(), plugin.getComponentLogger());
        PluginConfig.ReloadReport cfgReport = plugin.getPluginConfig().reload();
        plugin.getMessageService().setDefaultLocale(Locale.forLanguageTag(
                com.aether.config.core.AetherDataLayout.normalizeLocale(plugin.getPluginConfig().main().locale()).replace('_', '-')
        ));

        if (sender instanceof Player) {
            ConfigDiagnostics combined = new ConfigDiagnostics();
            combined.addAll(msgResult.diagnostics());
            combined.addAll(cfgReport.diagnostics());
            AetherCommandBridge.reportDiagnostics(sender, combined);
        }

        plugin.refreshConfiguredStackerProvider();
        plugin.reconcileHooks();
        plugin.invalidateRuntimeCaches();
        plugin.getChestManager().reloadProfiles();
        plugin.getChestManager().startAutoSaveTask();
        plugin.getSellNotifierService().start();
        plugin.getHologramService().reload();
        if (Bukkit.getPluginManager().isPluginEnabled("CraftEngine")
                && plugin.getCarrierBridge().isAvailable() != plugin.getPluginConfig().craftEngine().enabled()) {
            plugin.getLogger().warning("craftengine.enabled in config.yml changed; please restart the server for CraftEngine registration to take effect.");
            if (sender instanceof Player) {
                plugin.getMessageService().send(sender, "common.craftengine-restart-required");
            }
        }
        return (!msgResult.success() || !cfgReport.success())
                ? Reply.of("common.reload-partial-failure")
                : Reply.of("common.reload-success");
    }

    @Sub(value = "save", category = "admin", desc = "command.desc.save")
    @Perm("aetherchests.save")
    public void save(CommandContext ctx) {
        ctx.sendKey("common.save-started");
        plugin.getChestManager().flushDirtyAsync().thenAccept(count ->
                ctx.sendKey("common.save-finished", "count", count));
    }

    @Sub(value = "status", category = "inspect", desc = "command.desc.status")
    @Perm("aetherchests.status")
    public void status(CommandContext ctx) {
        Locale locale = ctx.locale();
        String nms = plugin.getNmsBridge() != null
                ? plugin.getNmsBridge().getClass().getSimpleName()
                : raw(locale, "common.none");
        ctx.sendKey("status.header");
        ctx.sendKey("status.line",
                "active", plugin.getChestManager().getActiveChests().size(),
                "profiles", plugin.getPluginConfig().allProfiles().size(),
                "database", plugin.getPluginConfig().main().database().type(),
                "nms", nms);
    }

    @Sub(value = "orphans list", category = "admin", desc = "command.desc.orphans-list")
    @Perm("aetherchests.admin")
    public void orphanList(CommandSender sender) {
        var quarantined = plugin.getChestManager().quarantined();
        plugin.getMessageService().send(sender, "orphans.list-header", TagArgs.of("count", quarantined.size()));
        quarantined.keySet().stream().map(com.aether.runtime.spatial.BlockPos::serialize).sorted()
                .limit(100).forEach(sender::sendMessage);
    }

    @Sub(value = "orphans tp <id...>", category = "admin", desc = "command.desc.orphans-tp")
    @Perm("aetherchests.admin")
    public void orphanTeleport(Player player, String id) {
        var position = orphanPosition(id);
        var location = position != null ? position.toCenterLocation() : null;
        if (location != null) player.teleportAsync(location);
        else plugin.getMessageService().send(player, "orphans.tp-not-found");
    }

    @Sub(value = "orphans restore <id...>", category = "admin", desc = "command.desc.orphans-restore")
    @Perm("aetherchests.admin")
    public void orphanRestore(CommandSender sender, String id) {
        var position = orphanPosition(id);
        if (position == null) {
            plugin.getMessageService().send(sender, "orphans.not-found");
            return;
        }
        plugin.getChestManager().restoreQuarantined(position, restored -> plugin.getScheduler().runGlobal(() ->
                plugin.getMessageService().send(sender, restored ? "orphans.restored" : "orphans.restore-unloaded")));
    }

    @Sub(value = "orphans purge [selection...]", category = "admin", desc = "command.desc.orphans-purge")
    @Perm("aetherchests.admin")
    public void orphanPurge(CommandSender sender, @Nullable String selection) {
        long cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(7).toMillis();
        if ("all".equals(selection)) {
            cutoff = Long.MAX_VALUE;
        } else if (selection != null) {
            var matcher = java.util.regex.Pattern.compile("--older-than ([0-9]{1,4})d").matcher(selection);
            if (!matcher.matches()) {
                plugin.getMessageService().send(sender, "orphans.purge-usage");
                return;
            }
            cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(Long.parseLong(matcher.group(1))).toMillis();
        }
        plugin.getChestManager().purgeQuarantined(cutoff).whenComplete((count, error) -> plugin.getScheduler().runGlobal(() -> {
            if (error == null) {
                plugin.getMessageService().send(sender, "orphans.purged", TagArgs.of("count", count));
            } else {
                plugin.getMessageService().send(sender, "orphans.purge-failed");
            }
        }));
    }

    private com.aether.runtime.spatial.BlockPos orphanPosition(String id) {
        try {
            var position = com.aether.runtime.spatial.BlockPos.deserialize(id);
            return plugin.getChestManager().quarantined().containsKey(position) ? position : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    @Sub(value = "notify", category = "general", desc = "command.desc.notify")
    @Perm("aetherchests.notify")
    public Reply notifyToggle(Player player) {
        boolean enabled = plugin.getSellNotifierService().toggleNotify(player.getUniqueId());
        return Reply.of(enabled ? "notify.enabled" : "notify.disabled");
    }

    private String localizedChestType(Locale locale, ChestType type) {
        String key = switch (type) {
            case CHEST -> "chest.type-chest";
            case STORAGE_UNIT -> "chest.type-storage-unit";
            case LINKED_CHEST -> "chest.type-linked-chest";
        };
        return raw(locale, key);
    }

    private String raw(Locale locale, String key) {
        return plugin.getMessageService().raw(locale, key);
    }

    private void sendInfoLine(CommandContext ctx, String key, String value) {
        ctx.sendKey("info.line", "key", key, "value", value);
    }
}
