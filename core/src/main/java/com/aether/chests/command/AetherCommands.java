package com.aether.chests.command;

import com.aether.command.CommandHelpers;
import com.aether.config.core.ReloadResult;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.MessagesConfig;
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
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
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

    public void register(Commands registrar) {
        var root = Commands.literal("aetherchests")
                .requires(CommandHelpers.permission("aetherchests.admin"))
                .then(Commands.literal("give")
                        .requires(CommandHelpers.permission("aetherchests.give"))
                        .then(Commands.argument("target", ArgumentTypes.player())
                                .then(Commands.argument("chest", StringArgumentType.word())
                                        .suggests((ctx, builder) -> CommandHelpers.suggestMatching(plugin.getPluginConfig().allProfiles().stream().map(ChestProfile::id).toList(), builder))
                                        .executes(ctx -> executeGive(ctx, 1))
                                        .then(Commands.argument("amount", IntegerArgumentType.integer(1, 2304))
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
                        .requires(CommandHelpers.permission("aetherchests.admin"))
                        .executes(this::executeStatus));

        registrar.register(root.build(), "AetherChests 管理命令", List.of("ac"));
    }


    private int executeStatus(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        String nms = plugin.getNmsBridge() != null ? plugin.getNmsBridge().getClass().getSimpleName() : "none";
        sender.sendMessage(plugin.getMessageService().deserialize(
                "<dark_gray>────── <gradient:#38bdf8:#818cf8>AetherChests 运行状态</gradient> <dark_gray>──────"
        ));
        sender.sendMessage(plugin.getMessageService().deserialize(
                "<gray>活跃箱子: <aqua>" + plugin.getChestManager().getActiveChests().size()
                        + "</aqua> <dark_gray>| <gray>箱子模板: <yellow>" + plugin.getPluginConfig().allProfiles().size()
                        + "</yellow> <dark_gray>| <gray>数据库: <white>" + plugin.getPluginConfig().main().database().type()
                        + "</white> <dark_gray>| <gray>NMS: <green>" + nms + "</green>"
        ));
        return Command.SINGLE_SUCCESS;
    }

    private int executeGive(CommandContext<CommandSourceStack> ctx, int amount) throws CommandSyntaxException {
        CommandSender sender = ctx.getSource().getSender();
        PlayerSelectorArgumentResolver resolver = ctx.getArgument("target", PlayerSelectorArgumentResolver.class);
        List<Player> targets = resolver.resolve(ctx.getSource());
        if (targets.isEmpty()) {
            plugin.getMessageService().send(sender, "common.invalid-player", Placeholder.unparsed("player", "unknown"));
            return Command.SINGLE_SUCCESS;
        }
        Player target = targets.get(0);

        String chestId = StringArgumentType.getString(ctx, "chest");
        ChestProfile profile = plugin.getPluginConfig().profile(chestId);
        if (profile == null) {
            plugin.getMessageService().send(sender, "common.invalid-chest", Placeholder.unparsed("chest", chestId));
            return Command.SINGLE_SUCCESS;
        }

        ItemStack item = plugin.getChestManager().createChestItem(profile, amount);
        Runnable giveTask = () -> ItemUtil.dropOrCollect(
                target,
                List.of(item),
                true,
                target.getLocation(),
                plugin.getStackerProvider()
        );
        if (Bukkit.isOwnedByCurrentRegion(target)) {
            giveTask.run();
        } else {
            target.getScheduler().run(plugin, t -> giveTask.run(), null);
        }

        TagResolver placeholders = TagResolver.builder()
                .resolver(Placeholder.unparsed("player", target.getName()))
                .resolver(Placeholder.unparsed("amount", String.valueOf(amount)))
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
        sendInfoLine(sender, "类型 (type)", profile.chestType().name());
        String handDesc = profile.carrier().craftEngineItemId() != null
                ? "CE:" + profile.carrier().craftEngineItemId()
                : profile.carrier().itemMaterial().name();
        String blockDesc = profile.carrier().craftEngineBlockId() != null
                ? "CE:" + profile.carrier().craftEngineBlockId()
                : profile.carrier().blockMaterial().name();
        sendInfoLine(sender, "手持物品", handDesc);
        if (profile.chestType() == ChestType.LINKED_CHEST) {
            sendInfoLine(sender, "绑定手持继承父箱", String.valueOf(profile.carrier().inheritParentItem()));
            sendInfoLine(sender, "放置外观覆盖父箱", profile.carrier().overrideParentBlock() ? blockDesc : "继承父箱");
            sendInfoLine(sender, "粒子效果覆盖父箱", profile.visuals().overrideParentParticles()
                    ? "开启 (常驻 " + profile.visuals().idleParticles().size() + ")" : "继承父箱");
            plugin.getMessageService().send(sender, "info.footer");
            return Command.SINGLE_SUCCESS;
        }
        sendInfoLine(sender, "放置方块", blockDesc);
        sendInfoLine(sender, "容量槽位", String.valueOf(profile.storage().defaultSize()));
        ChestProfile.SuctionSpec suction = profile.suction();
        String suctionDesc;
        if (!suction.enabled()) {
            suctionDesc = "关闭";
        } else if (suction.chunk()) {
            suctionDesc = "整区块 (Y±" + suction.rangeY() + ")";
        } else if (suction.rangeX() == suction.rangeY()
                && suction.rangeY() == suction.rangeZ()) {
            suctionDesc = "半径 " + suction.rangeX();
        } else {
            suctionDesc = "X±" + suction.rangeX()
                    + " Y±" + suction.rangeY()
                    + " Z±" + suction.rangeZ();
        }
        sendInfoLine(sender, "自动吸取", suctionDesc);
        sendInfoLine(sender, "粒子特效数量", String.valueOf(profile.visuals().idleParticles().size()));
        sendInfoLine(sender, "全息显示", profile.visuals().hologram().enabled() ? "开启" : "关闭");
        sendInfoLine(sender, "售卖模式 (接口)", profile.sell().enabled() ? "开启 (x" + profile.sell().multiplier() + ")" : "关闭");
        sendInfoLine(sender, "破坏自动拾取", String.valueOf(profile.interaction().autoCollect()));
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
                    Placeholder.unparsed("type", profile.chestType().name()),
                    Placeholder.component("display", profile.displayName()));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int executeReload(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        ReloadResult<MessagesConfig> msgResult = plugin.getMessageService().reload();
        PaperDiagnostics.flush(msgResult.diagnostics(), plugin.getComponentLogger());
        PluginConfig.ReloadReport cfgReport = plugin.getPluginConfig().reload();

        if (sender instanceof Player) {
            ConfigDiagnostics combined = new ConfigDiagnostics();
            combined.addAll(msgResult.diagnostics());
            combined.addAll(cfgReport.diagnostics());
            if (!combined.isEmpty()) {
                PaperDiagnostics.send(combined, sender);
            }
        }

        plugin.refreshConfiguredStackerProvider();
        plugin.getChestManager().reloadProfiles();
        plugin.getChestManager().startAutoSaveTask();
        plugin.getSellNotifierService().start();
        plugin.getHologramService().reload();
        if (Bukkit.getPluginManager().isPluginEnabled("CraftEngine")
                && plugin.getCarrierBridge().isAvailable() != plugin.getPluginConfig().craftEngine().enabled()) {
            plugin.getLogger().warning("craftengine.enabled in config.yml changed; please restart the server for CraftEngine registration to take effect.");
            if (sender instanceof Player) {
                sender.sendMessage(plugin.getMessageService().deserialize(
                        "<yellow>[AetherChests] 检测到 craftengine.enabled 配置变更，需重启服务器后才能重新注册或关闭 CraftEngine 联动。"));
            }
        }
        if (!msgResult.success() || !cfgReport.success()) {
            sender.sendMessage(plugin.getMessageService().deserialize(
                    "<prefix><yellow>部分配置存在错误，已自动回滚保留先前有效快照，请根据诊断提示修复后重试。"));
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
