package com.aether.chests.config;

import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Declarative localization message schema for {@code messages.yml} bound via {@code aether-config}.
 */
@Header("AetherChests 本地化消息配置（支持 MiniMessage 与 {占位符}）")
public record MessagesConfig(
        @Default("<dark_gray>[<gradient:#38bdf8:#818cf8><bold>AetherChests</bold></gradient><dark_gray>] ")
        String prefix,

        @Default("<prefix><red>你没有权限执行此操作。")
        String noPermission,

        @Default("<prefix><red>该命令仅限玩家在游戏内执行。")
        String playerOnly,

        @Default("<prefix><red>找不到在线玩家: <white>{player}")
        String invalidPlayer,

        @Default("<prefix><red>未找到名为 <white>{chest}</white> 的箱子配置。")
        String invalidChest,

        @Default("<prefix><red>请输入大于 0 的有效数量。")
        String invalidAmount,

        @Default("<prefix><green>已成功放置 <white>{name}</white>。")
        String chestPlaced,

        @Default("<prefix><yellow>已拆除 <white>{name}</white>。")
        String chestBroken,

        @Default("<prefix><green>已给予 <white>{player}</white> x<yellow>{amount}</yellow> <white>{name}</white>。")
        String chestGiveSender,

        @Default("<prefix><green>你收到了 x<yellow>{amount}</yellow> <white>{name}</white>。")
        String chestGiveReceiver,

        @Default("<prefix><green>配置文件与消息已成功重载。")
        String reloadSuccess,

        @Default("<prefix><gray>正在将所有待保存箱子数据异步写入数据库...")
        String saveStarted,

        @Default("<prefix><green>保存完成，本次共提交 <yellow>{count}</yellow> 个变更箱子。")
        String saveFinished,

        @Default("<dark_gray>────── <gradient:#38bdf8:#818cf8><bold>已加载箱子模板 ({count})</bold></gradient> <dark_gray>──────")
        String listHeader,

        @Default("<gray>- <aqua>{id}</aqua> <dark_gray>(<white>{type}</white>) <gray>→ {display}")
        String listEntry,

        @Default("<dark_gray>────── <gradient:#38bdf8:#818cf8><bold>箱子模板详情: {id}</bold></gradient> <dark_gray>──────")
        String infoHeader,

        @Default("<gray>{key}: <white>{value}")
        String infoLine,

        @Default("<dark_gray>──────────────────────────────────")
        String infoFooter,

        @Default("<prefix><red>特殊箱子不允许与相邻箱子合并为大箱子。")
        String doubleChestBlocked,

        @Default("<prefix><red>不允许在特殊箱子的相邻六格（上下前后左右）内再放置特殊箱子。")
        String adjacentSpecialChestBlocked,

        @Default("<prefix><red>该存储单元已绑定物品: <white>{item}</white>，无法存入其他物品！")
        String storageWrongItem,

        @Default("<prefix><red>该存储单元已达到最大存储上限！")
        String storageFull,

        @Default("<prefix><red>该链接箱尚未绑定父箱！请手持并左键点击目标箱子进行绑定。")
        String linkedChestUnbound,

        @Default("<prefix><green>已将链接箱绑定至 <white>{parent}</white> <gray>({world}: {x}, {y}, {z})</gray>。")
        String linkedChestBound,

        @Default("<prefix><red>目标父箱不存在或已被破坏，无法链接或放置！")
        String linkedChestParentMissing,

        @Default("<prefix><red>该链接箱所关联的父箱已被破坏，链接已失效。")
        String linkedChestInvalidated,

        @Default("<prefix><red>只有父箱主人 <white>{owner}</white> 才能绑定或放置此链接箱。")
        String linkedChestNotOwner,

        @Default("<prefix><red>你在此领地或空岛没有权限操作该箱子。")
        String protectionNoPermission,

        @Default("<dark_gray>────── <gradient:#ec4899:#f472b6><bold>自动售卖箱收益汇总</bold></gradient> <dark_gray>──────")
        String sellNotifyHeader,

        @Default("<gray>- <white>{item}</white> <gray>x<yellow>{amount}</yellow> → <green>+{price}</green>")
        String sellNotifyLine,

        @Default("<dark_gray>└─ <gray>本周期总收益: <gold><bold>+{total}</bold></gold>")
        String sellNotifyFooter
) {

    public static final MessagesConfig DEFAULT = new MessagesConfig(
            "<dark_gray>[<gradient:#38bdf8:#818cf8><bold>AetherChests</bold></gradient><dark_gray>] ",
            "<prefix><red>你没有权限执行此操作。",
            "<prefix><red>该命令仅限玩家在游戏内执行。",
            "<prefix><red>找不到在线玩家: <white>{player}",
            "<prefix><red>未找到名为 <white>{chest}</white> 的箱子配置。",
            "<prefix><red>请输入大于 0 的有效数量。",
            "<prefix><green>已成功放置 <white>{name}</white>。",
            "<prefix><yellow>已拆除 <white>{name}</white>。",
            "<prefix><green>已给予 <white>{player}</white> x<yellow>{amount}</yellow> <white>{name}</white>。",
            "<prefix><green>你收到了 x<yellow>{amount}</yellow> <white>{name}</white>。",
            "<prefix><green>配置文件与消息已成功重载。",
            "<prefix><gray>正在将所有待保存箱子数据异步写入数据库...",
            "<prefix><green>保存完成，本次共提交 <yellow>{count}</yellow> 个变更箱子。",
            "<dark_gray>────── <gradient:#38bdf8:#818cf8><bold>已加载箱子模板 ({count})</bold></gradient> <dark_gray>──────",
            "<gray>- <aqua>{id}</aqua> <dark_gray>(<white>{type}</white>) <gray>→ {display}",
            "<dark_gray>────── <gradient:#38bdf8:#818cf8><bold>箱子模板详情: {id}</bold></gradient> <dark_gray>──────",
            "<gray>{key}: <white>{value}",
            "<dark_gray>──────────────────────────────────",
            "<prefix><red>特殊箱子不允许与相邻箱子合并为大箱子。",
            "<prefix><red>不允许在特殊箱子的相邻六格（上下前后左右）内再放置特殊箱子。",
            "<prefix><red>该存储单元已绑定物品: <white>{item}</white>，无法存入其他物品！",
            "<prefix><red>该存储单元已达到最大存储上限！",
            "<prefix><red>该链接箱尚未绑定父箱！请手持并左键点击目标箱子进行绑定。",
            "<prefix><green>已将链接箱绑定至 <white>{parent}</white> <gray>({world}: {x}, {y}, {z})</gray>。",
            "<prefix><red>目标父箱不存在或已被破坏，无法链接或放置！",
            "<prefix><red>该链接箱所关联的父箱已被破坏，链接已失效。",
            "<prefix><red>只有父箱主人 <white>{owner}</white> 才能绑定或放置此链接箱。",
            "<prefix><red>你在此领地或空岛没有权限操作该箱子。",
            "<dark_gray>────── <gradient:#ec4899:#f472b6><bold>自动售卖箱收益汇总</bold></gradient> <dark_gray>──────",
            "<gray>- <white>{item}</white> <gray>x<yellow>{amount}</yellow> → <green>+{price}</green>",
            "<dark_gray>└─ <gray>本周期总收益: <gold><bold>+{total}</bold></gold>"
    );

    public MessagesConfig {
        prefix = nonNull(prefix);
        noPermission = nonNull(noPermission);
        playerOnly = nonNull(playerOnly);
        invalidPlayer = nonNull(invalidPlayer);
        invalidChest = nonNull(invalidChest);
        invalidAmount = nonNull(invalidAmount);
        chestPlaced = nonNull(chestPlaced);
        chestBroken = nonNull(chestBroken);
        chestGiveSender = nonNull(chestGiveSender);
        chestGiveReceiver = nonNull(chestGiveReceiver);
        reloadSuccess = nonNull(reloadSuccess);
        saveStarted = nonNull(saveStarted);
        saveFinished = nonNull(saveFinished);
        listHeader = nonNull(listHeader);
        listEntry = nonNull(listEntry);
        infoHeader = nonNull(infoHeader);
        infoLine = nonNull(infoLine);
        infoFooter = nonNull(infoFooter);
        doubleChestBlocked = nonNull(doubleChestBlocked);
        adjacentSpecialChestBlocked = nonNull(adjacentSpecialChestBlocked);
        storageWrongItem = nonNull(storageWrongItem);
        storageFull = nonNull(storageFull);
        linkedChestUnbound = nonNull(linkedChestUnbound);
        linkedChestBound = nonNull(linkedChestBound);
        linkedChestParentMissing = nonNull(linkedChestParentMissing);
        linkedChestInvalidated = nonNull(linkedChestInvalidated);
        linkedChestNotOwner = nonNull(linkedChestNotOwner);
        protectionNoPermission = nonNull(protectionNoPermission);
        sellNotifyHeader = nonNull(sellNotifyHeader);
        sellNotifyLine = nonNull(sellNotifyLine);
        sellNotifyFooter = nonNull(sellNotifyFooter);
    }

    public Map<String, String> toMap() {
        return Map.ofEntries(
                Map.entry("prefix", prefix),
                Map.entry("no-permission", noPermission),
                Map.entry("player-only", playerOnly),
                Map.entry("invalid-player", invalidPlayer),
                Map.entry("invalid-chest", invalidChest),
                Map.entry("invalid-amount", invalidAmount),
                Map.entry("chest-placed", chestPlaced),
                Map.entry("chest-broken", chestBroken),
                Map.entry("chest-give-sender", chestGiveSender),
                Map.entry("chest-give-receiver", chestGiveReceiver),
                Map.entry("reload-success", reloadSuccess),
                Map.entry("save-started", saveStarted),
                Map.entry("save-finished", saveFinished),
                Map.entry("list-header", listHeader),
                Map.entry("list-entry", listEntry),
                Map.entry("info-header", infoHeader),
                Map.entry("info-line", infoLine),
                Map.entry("info-footer", infoFooter),
                Map.entry("double-chest-blocked", doubleChestBlocked),
                Map.entry("adjacent-special-chest-blocked", adjacentSpecialChestBlocked),
                Map.entry("storage-wrong-item", storageWrongItem),
                Map.entry("storage-full", storageFull),
                Map.entry("linked-chest-unbound", linkedChestUnbound),
                Map.entry("linked-chest-bound", linkedChestBound),
                Map.entry("linked-chest-parent-missing", linkedChestParentMissing),
                Map.entry("linked-chest-invalidated", linkedChestInvalidated),
                Map.entry("linked-chest-not-owner", linkedChestNotOwner),
                Map.entry("protection-no-permission", protectionNoPermission),
                Map.entry("sell-notify-header", sellNotifyHeader),
                Map.entry("sell-notify-line", sellNotifyLine),
                Map.entry("sell-notify-footer", sellNotifyFooter)
        );
    }

    private static String nonNull(@Nullable String s) {
        return s != null ? s : "";
    }
}
