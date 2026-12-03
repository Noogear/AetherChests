package com.aether.chests.command;

import com.aether.command.AetherCommandRegistrar;
import com.aether.command.CommandHelpers;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.util.ItemUtil;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.List;

/**
 * Paper Brigadier command tree registered under /aetherchests (/ac).
 */
public final class AetherCommands {

    private final AetherChestsPlugin plugin;

    public AetherCommands(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public void register(AetherCommandRegistrar registrar) {
        var cmdCfg = plugin.getPluginConfig().commands();
        var root = Commands.literal(cmdCfg.primary())
                .requires(src -> {
                    CommandSender s = src.getSender();
                    return s.hasPermission("aetherchests.admin")
                            || s.hasPermission("aetherchests.give")
                            || s.hasPermission("aetherchests.info")
                            || s.hasPermission("aetherchests.list")
                            || s.hasPermission("aetherchests.reload")
                            || s.hasPermission("aetherchests.save")
                            || s.hasPermission("aetherchests.status")
                            || s.hasPermission("aetherchests.notify");
                })
                .then(Commands.literal("give")
                        .requires(CommandHelpers.permission("aetherchests.give"))
                        .then(Commands.argument("target", ArgumentTypes.player())
                                .then(Commands.argument("chest", StringArgumentType.word())
                                        .suggests((ctx, builder) -> CommandHelpers.suggestMatching(plugin.getPluginConfig().allProfiles().stream().map(ChestProfile::id).toList(), builder))
                                        .executes(ctx -> executeGive(ctx, -1))
                                        .then(Commands.argument("amount", IntegerArgumentType.integer(1, cmdCfg.maxGiveAmount()))
                                                .executes(ctx -> executeGive(ctx, IntegerArgumentType.getInteger(ctx, "amount")))))))
                .then(Commands.literal("info")
                        .requires(CommandHelpers.permission("aetherchests.info"))
                        .then(Commands.argument("chest", StringArgumentType.word())
                                .suggests((ctx, builder) -> CommandHelpers.suggestMatching(plugin.getPluginConfig().allProfiles().stream().map(ChestProfile::id).toList(), builder))
                                .executes(this::executeInfo)))
                .then(Commands.literal("list")
                        .requires(CommandHelpers.permission("aetherchests.list"))
                        .executes(this::executeList))
                .then(Commands.literal("reload")
                        .requires(CommandHelpers.permission("aetherchests.reload"))
                        .executes(this::executeReload))
                .then(Commands.literal("save")
                        .requires(CommandHelpers.permission("aetherchests.save"))
                        .executes(this::executeSave))
                .then(Commands.literal("status")
                        .requires(src -> src.getSender().hasPermission("aetherchests.status")
                                || src.getSender().hasPermission("aetherchests.admin"))
                        .executes(this::executeStatus))
                .then(Commands.literal("notify")
                        .requires(src -> src.getSender() instanceof Player
                                && (src.getSender().hasPermission("aetherchests.notify")
                                        || src.getSender().hasPermission("aetherchests.admin")))
                        .executes(this::executeNotify));

        registrar.register(root, cmdCfg.description(), cmdCfg.aliases());
    }

    private int executeNotify(CommandContext<CommandSourceStack> ctx) {
        if (!(ctx.getSource().getSender() instanceof Player player)) {
            return Command.SINGLE_SUCCESS;
        }
        boolean enabled = plugin.getSellNotifierService().toggleNotify(player.getUniqueId());
        plugin.getMessageService().send(player, enabled ? "notify.enabled" : "notify.disabled");
        return Command.SINGLE_SUCCESS;
    }

    private String localizedChestType(CommandSender sender, ChestType type) {
        String key = switch (type) {
            case CHEST -> "chest.type-chest";
            case STORAGE_UNIT -> "chest.type-storage-unit";
            case LINKED_CHEST -> "chest.type-linked-chest";
        };
        return rawFor(sender, key, type.name());
    }


    private int executeStatus(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        String nms = plugin.getNmsBridge() != null
                ? plugin.getNmsBridge().getClass().getSimpleName()
                : rawFor(sender, "common.none", "none");
        plugin.getMessageService().send(sender, "status.header");
        plugin.getMessageService().send(sender, "status.line",
                Placeholder.unparsed("active", String.valueOf(plugin.getChestManager().getActiveChests().size())),
                Placeholder.unparsed("profiles", String.valueOf(plugin.getPluginConfig().allProfiles().size())),
                Placeholder.unparsed("database", plugin.getPluginConfig().main().database().type()),
                Placeholder.unparsed("nms", nms));
        return Command.SINGLE_SUCCESS;
    }

    private String rawFor(CommandSender sender, String key, String fallback) {
        java.util.Locale loc = sender instanceof Player p ? p.locale() : plugin.getMessageService().defaultLocale();
        String val = plugin.getMessageService().raw(loc, key);
        return val.isEmpty() ? fallback : val;
    }

    private int executeGive(CommandContext<CommandSourceStack> ctx, int amount) throws CommandSyntaxException {
        CommandSender sender = ctx.getSource().getSender();
        Player target = CommandHelpers.resolveSinglePlayer(ctx, "target");
        if (target == null) {
            plugin.getMessageService().send(sender, "common.invalid-player", Placeholder.unparsed("player", "unknown"));
            return Command.SINGLE_SUCCESS;
        }

        String chestId = StringArgumentType.getString(ctx, "chest");
        ChestProfile profile = plugin.getPluginConfig().profile(chestId);
        if (profile == null) {
            plugin.getMessageService().send(sender, "common.invalid-chest", Placeholder.unparsed("chest", chestId));
            return Command.SINGLE_SUCCESS;
        }

        int effectiveAmount = amount > 0
                ? Math.min(amount, plugin.getPluginConfig().commands().maxGiveAmount())
                : Math.min(profile.carrier().defaultItemAmount(), plugin.getPluginConfig().commands().maxGiveAmount());
        ItemStack item = plugin.getChestManager().createChestItem(profile, effectiveAmount);
        plugin.getScheduler().runHereOrForEntity(target, () -> ItemUtil.dropOrCollect(
                target,
                List.of(item),
                true,
                target.getLocation(),
                plugin.getStackerProvider()
        ), null);

        TagResolver placeholders = TagResolver.builder()
                .resolver(Placeholder.unparsed("player", target.getName()))
                .resolver(Placeholder.unparsed("amount", String.valueOf(effectiveAmount)))
                .resolver(Placeholder.component("name", profile.displayName()))
                .build();
        plugin.getMessageService().send(sender, "chest.give-sender", placeholders);
        plugin.getMessageService().send(target, "chest.give-receiver", placeholders);
        return Command.SINGLE_SUCCESS;
    }

    private int executeInfo(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        String chestId = StringArgumentType.getString(ctx, "chest");
        ChestProfile profile = plugin.getPluginConfig().profile(chestId);
        if (profile == null) {
            plugin.getMessageService().send(sender, "common.invalid-chest", Placeholder.unparsed("chest", chestId));
            return Command.SINGLE_SUCCESS;
        }

        plugin.getMessageService().send(sender, "info.header", Placeholder.unparsed("id", profile.id()));
        String enabledLbl = rawFor(sender, "common.enabled", "Enabled");
        String disabledLbl = rawFor(sender, "common.disabled", "Disabled");
        String inheritLbl = rawFor(sender, "info.value-inherit-parent", "Inherit parent");
        sendInfoLine(sender, rawFor(sender, "info.label-type", "Type"), localizedChestType(sender, profile.chestType()));
        String handDesc = profile.carrier().craftEngineItemId() != null
                ? "CE:" + profile.carrier().craftEngineItemId()
                : profile.carrier().itemMaterial().name();
        String blockDesc = profile.carrier().craftEngineBlockId() != null
                ? "CE:" + profile.carrier().craftEngineBlockId()
                : profile.carrier().blockMaterial().name();
        sendInfoLine(sender, rawFor(sender, "info.label-hand-item", "Hand Item"), handDesc);
        if (profile.chestType() == ChestType.LINKED_CHEST) {
            sendInfoLine(sender, rawFor(sender, "info.label-inherit-parent-item", "Inherit Parent Item"),
                    profile.carrier().inheritParentItem() ? enabledLbl : disabledLbl);
            sendInfoLine(sender, rawFor(sender, "info.label-override-parent-block", "Block Appearance"),
                    profile.carrier().overrideParentBlock() ? blockDesc : inheritLbl);
            sendInfoLine(sender, rawFor(sender, "info.label-override-parent-particles", "Particles"),
                    profile.visuals().overrideParentParticles()
                            ? enabledLbl + " (" + profile.visuals().idleParticles().size() + ")" : inheritLbl);
            plugin.getMessageService().send(sender, "info.footer");
            return Command.SINGLE_SUCCESS;
        }
        sendInfoLine(sender, rawFor(sender, "info.label-block", "Placed Block"), blockDesc);
        sendInfoLine(sender, rawFor(sender, "info.label-slots", "Slots"), String.valueOf(profile.storage().defaultSize()));
        ChestProfile.SuctionSpec suction = profile.suction();
        String suctionDesc;
        if (!suction.enabled()) {
            suctionDesc = disabledLbl;
        } else if (suction.chunk()) {
            suctionDesc = rawFor(sender, "info.value-suction-chunk", "Chunk") + " (Y±" + suction.rangeY() + ")";
        } else if (suction.rangeX() == suction.rangeY()
                && suction.rangeY() == suction.rangeZ()) {
            suctionDesc = rawFor(sender, "info.value-suction-radius", "Radius") + " " + suction.rangeX();
        } else {
            suctionDesc = "X±" + suction.rangeX()
                    + " Y±" + suction.rangeY()
                    + " Z±" + suction.rangeZ();
        }
        sendInfoLine(sender, rawFor(sender, "info.label-suction", "Auto-Suction"), suctionDesc);
        sendInfoLine(sender, rawFor(sender, "info.label-particles", "Idle Particles"), String.valueOf(profile.visuals().idleParticles().size()));
        sendInfoLine(sender, rawFor(sender, "info.label-hologram", "Hologram"), profile.visuals().hologram().enabled() ? enabledLbl : disabledLbl);
        sendInfoLine(sender, rawFor(sender, "info.label-sell", "Auto-Sell"),
                profile.sell().enabled() ? enabledLbl + " (x" + profile.sell().multiplier() + ")" : disabledLbl);
        sendInfoLine(sender, rawFor(sender, "info.label-auto-collect", "Auto-Collect"),
                profile.interaction().autoCollect() ? enabledLbl : disabledLbl);
        plugin.getMessageService().send(sender, "info.footer");
        return Command.SINGLE_SUCCESS;
    }

    private void sendInfoLine(CommandSender sender, String key, String value) {
        plugin.getMessageService().send(sender, "info.line",
                Placeholder.unparsed("key", key),
                Placeholder.unparsed("value", value));
    }

    private int executeList(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        Collection<ChestProfile> profiles = plugin.getPluginConfig().allProfiles();
        plugin.getMessageService().send(sender, "list.header", Placeholder.unparsed("count", String.valueOf(profiles.size())));
        for (ChestProfile profile : profiles) {
            plugin.getMessageService().send(sender, "list.entry",
                    Placeholder.unparsed("id", profile.id()),
                    Placeholder.unparsed("type", localizedChestType(sender, profile.chestType())),
                    Placeholder.component("display", profile.displayName()));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int executeReload(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        var msgResult = plugin.getMessageService().reload();
        PaperDiagnostics.flush(msgResult.diagnostics(), plugin.getComponentLogger());
        PluginConfig.ReloadReport cfgReport = plugin.getPluginConfig().reload();
        plugin.getMessageService().setDefaultLocale(java.util.Locale.forLanguageTag(
                com.aether.config.core.AetherDataLayout.normalizeLocale(plugin.getPluginConfig().main().locale()).replace('_', '-')
        ));

        if (sender instanceof Player) {
            ConfigDiagnostics combined = new ConfigDiagnostics();
            combined.addAll(msgResult.diagnostics());
            combined.addAll(cfgReport.diagnostics());
            CommandHelpers.reportDiagnostics(sender, combined);
        }

        plugin.refreshConfiguredStackerProvider();
        plugin.getProtectionService().refreshConfig();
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
        if (!msgResult.success() || !cfgReport.success()) {
            plugin.getMessageService().send(sender, "common.reload-partial-failure");
        } else {
            plugin.getMessageService().send(sender, "common.reload-success");
        }
        return Command.SINGLE_SUCCESS;
    }

    private int executeSave(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        plugin.getMessageService().send(sender, "common.save-started");
        plugin.getChestManager().flushDirtyAsync().thenAccept(count ->
                plugin.getMessageService().send(sender, "common.save-finished",
                        Placeholder.unparsed("count", String.valueOf(count))));
        return Command.SINGLE_SUCCESS;
    }
}
