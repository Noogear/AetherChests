package com.aether.chests.config;

import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Two-level sectioned localization schema for {@code lang/<locale>.yml}.
 */
@Header("AetherChests 本地化消息配置（两级模块分节，支持 MiniMessage 与 <key> 占位符）")
public record MessagesConfig(
        @Default("<gradient:#38bdf8:#818cf8>AetherChests</gradient> <dark_gray>»</dark_gray> ")
        String prefix,
        Common common,
        Chest chest,
        Storage storage,
        Linked linked,
        ListView list,
        InfoView info,
        SellNotify sell
) {
    public record Common(
            @Default("<red>你没有权限执行此操作。") String noPermission,
            @Default("<red>该命令仅限玩家在游戏内执行。") String playerOnly,
            @Default("<red>找不到在线玩家 <white><player></white>。") String invalidPlayer,
            @Default("<red>未找到名为 <white><chest></white> 的箱子配置。") String invalidChest,
            @Default("<red>请输入大于 <yellow>0</yellow> 的有效数量。") String invalidAmount,
            @Default("<green>配置文件与语言文件已 <aqua>重载完成</aqua>。") String reloadSuccess,
            @Default("<gray>正在将待保存箱子数据 <aqua>异步写入</aqua> 数据库...") String saveStarted,
            @Default("<green>保存完成，共提交 <yellow><count></yellow> 个变更箱子。") String saveFinished
    ) {
        public static final Common DEFAULT = new Common(
                "<red>你没有权限执行此操作。",
                "<red>该命令仅限玩家在游戏内执行。",
                "<red>找不到在线玩家 <white><player></white>。",
                "<red>未找到名为 <white><chest></white> 的箱子配置。",
                "<red>请输入大于 <yellow>0</yellow> 的有效数量。",
                "<green>配置文件与语言文件已 <aqua>重载完成</aqua>。",
                "<gray>正在将待保存箱子数据 <aqua>异步写入</aqua> 数据库...",
                "<green>保存完成，共提交 <yellow><count></yellow> 个变更箱子。"
        );
    }

    public record Chest(
            @Default("<green>已放置 <aqua><name></aqua>。") String placed,
            @Default("<yellow>已拆除 <white><name></white>。") String broken,
            @Default("<green>已给予 <white><player></white> <yellow>x<amount></yellow> <aqua><name></aqua>。") String giveSender,
            @Default("<green>你收到了 <yellow>x<amount></yellow> <aqua><name></aqua>。") String giveReceiver,
            @Default("<red>特殊箱子不允许与相邻箱子合并为大箱子。") String doubleChestBlocked,
            @Default("<red>不允许在特殊箱子的相邻六格内再放置特殊箱子。") String adjacentSpecialChestBlocked,
            @Default("<red>你在此领地或空岛没有权限操作该箱子。") String protectionNoPermission
    ) {
        public static final Chest DEFAULT = new Chest(
                "<green>已放置 <aqua><name></aqua>。",
                "<yellow>已拆除 <white><name></white>。",
                "<green>已给予 <white><player></white> <yellow>x<amount></yellow> <aqua><name></aqua>。",
                "<green>你收到了 <yellow>x<amount></yellow> <aqua><name></aqua>。",
                "<red>特殊箱子不允许与相邻箱子合并为大箱子。",
                "<red>不允许在特殊箱子的相邻六格内再放置特殊箱子。",
                "<red>你在此领地或空岛没有权限操作该箱子。"
        );
    }

    public record Storage(
            @Default("<red>该存储单元已绑定 <white><item></white>，无法存入其他物品。") String wrongItem,
            @Default("<red>该存储单元已达到 <yellow>最大存储上限</yellow>。") String full
    ) {
        public static final Storage DEFAULT = new Storage(
                "<red>该存储单元已绑定 <white><item></white>，无法存入其他物品。",
                "<red>该存储单元已达到 <yellow>最大存储上限</yellow>。"
        );
    }

    public record Linked(
            @Default("<red>该链接箱尚未绑定父箱，请手持并 <yellow>左键点击</yellow> 目标箱子进行绑定。") String unbound,
            @Default("<green>已将链接箱绑定至 <aqua><parent></aqua> <gray>(<world>: <x>, <y>, <z>)</gray>。") String bound,
            @Default("<red>目标父箱不存在或已被破坏，无法链接或放置。") String parentMissing,
            @Default("<red>该链接箱所关联的父箱已被破坏，链接已 <yellow>失效</yellow>。") String invalidated,
            @Default("<red>只有父箱主人 <white><owner></white> 才能绑定或放置此链接箱。") String notOwner
    ) {
        public static final Linked DEFAULT = new Linked(
                "<red>该链接箱尚未绑定父箱，请手持并 <yellow>左键点击</yellow> 目标箱子进行绑定。",
                "<green>已将链接箱绑定至 <aqua><parent></aqua> <gray>(<world>: <x>, <y>, <z>)</gray>。",
                "<red>目标父箱不存在或已被破坏，无法链接或放置。",
                "<red>该链接箱所关联的父箱已被破坏，链接已 <yellow>失效</yellow>。",
                "<red>只有父箱主人 <white><owner></white> 才能绑定或放置此链接箱。"
        );
    }

    public record ListView(
            @Default("<dark_gray>────── <gradient:#38bdf8:#818cf8>已加载箱子模板 (<count>)</gradient> <dark_gray>──────") String header,
            @Default("<gray>- <aqua><id></aqua> <dark_gray>(<white><type></white>) <gray>→ <display>") String entry
    ) {
        public static final ListView DEFAULT = new ListView(
                "<dark_gray>────── <gradient:#38bdf8:#818cf8>已加载箱子模板 (<count>)</gradient> <dark_gray>──────",
                "<gray>- <aqua><id></aqua> <dark_gray>(<white><type></white>) <gray>→ <display>"
        );
    }

    public record InfoView(
            @Default("<dark_gray>────── <gradient:#38bdf8:#818cf8>箱子模板详情: <id></gradient> <dark_gray>──────") String header,
            @Default("<gray><key>: <white><value>") String line,
            @Default("<dark_gray>──────────────────────────────────") String footer
    ) {
        public static final InfoView DEFAULT = new InfoView(
                "<dark_gray>────── <gradient:#38bdf8:#818cf8>箱子模板详情: <id></gradient> <dark_gray>──────",
                "<gray><key>: <white><value>",
                "<dark_gray>──────────────────────────────────"
        );
    }

    public record SellNotify(
            @Default("<dark_gray>────── <gradient:#38bdf8:#818cf8>自动售卖箱收益汇总</gradient> <dark_gray>──────") String header,
            @Default("<gray>- <white><item></white> <gray>x<yellow><amount></yellow> → <green>+<price></green>") String line,
            @Default("<dark_gray>└─ <gray>本周期总收益: <gold>+<total></gold>") String footer
    ) {
        public static final SellNotify DEFAULT = new SellNotify(
                "<dark_gray>────── <gradient:#38bdf8:#818cf8>自动售卖箱收益汇总</gradient> <dark_gray>──────",
                "<gray>- <white><item></white> <gray>x<yellow><amount></yellow> → <green>+<price></green>",
                "<dark_gray>└─ <gray>本周期总收益: <gold>+<total></gold>"
        );
    }

    public static final MessagesConfig DEFAULT = new MessagesConfig(
            "<gradient:#38bdf8:#818cf8>AetherChests</gradient> <dark_gray>»</dark_gray> ",
            Common.DEFAULT,
            Chest.DEFAULT,
            Storage.DEFAULT,
            Linked.DEFAULT,
            ListView.DEFAULT,
            InfoView.DEFAULT,
            SellNotify.DEFAULT
    );

    public MessagesConfig {
        prefix = nonNull(prefix);
        common = common != null ? common : Common.DEFAULT;
        chest = chest != null ? chest : Chest.DEFAULT;
        storage = storage != null ? storage : Storage.DEFAULT;
        linked = linked != null ? linked : Linked.DEFAULT;
        list = list != null ? list : ListView.DEFAULT;
        info = info != null ? info : InfoView.DEFAULT;
        sell = sell != null ? sell : SellNotify.DEFAULT;
    }

    public Map<String, String> toMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("prefix", prefix);
        putBoth(map, "common.no-permission", "no-permission", common.noPermission());
        putBoth(map, "common.player-only", "player-only", common.playerOnly());
        putBoth(map, "common.invalid-player", "invalid-player", common.invalidPlayer());
        putBoth(map, "common.invalid-chest", "invalid-chest", common.invalidChest());
        putBoth(map, "common.invalid-amount", "invalid-amount", common.invalidAmount());
        putBoth(map, "common.reload-success", "reload-success", common.reloadSuccess());
        putBoth(map, "common.save-started", "save-started", common.saveStarted());
        putBoth(map, "common.save-finished", "save-finished", common.saveFinished());
        putBoth(map, "chest.placed", "chest-placed", chest.placed());
        putBoth(map, "chest.broken", "chest-broken", chest.broken());
        putBoth(map, "chest.give-sender", "chest-give-sender", chest.giveSender());
        putBoth(map, "chest.give-receiver", "chest-give-receiver", chest.giveReceiver());
        putBoth(map, "chest.double-chest-blocked", "double-chest-blocked", chest.doubleChestBlocked());
        putBoth(map, "chest.adjacent-special-chest-blocked", "adjacent-special-chest-blocked", chest.adjacentSpecialChestBlocked());
        putBoth(map, "chest.protection-no-permission", "protection-no-permission", chest.protectionNoPermission());
        putBoth(map, "storage.wrong-item", "storage-wrong-item", storage.wrongItem());
        putBoth(map, "storage.full", "storage-full", storage.full());
        putBoth(map, "linked.unbound", "linked-chest-unbound", linked.unbound());
        putBoth(map, "linked.bound", "linked-chest-bound", linked.bound());
        putBoth(map, "linked.parent-missing", "linked-chest-parent-missing", linked.parentMissing());
        putBoth(map, "linked.invalidated", "linked-chest-invalidated", linked.invalidated());
        putBoth(map, "linked.not-owner", "linked-chest-not-owner", linked.notOwner());
        putBoth(map, "list.header", "list-header", list.header());
        putBoth(map, "list.entry", "list-entry", list.entry());
        putBoth(map, "info.header", "info-header", info.header());
        putBoth(map, "info.line", "info-line", info.line());
        putBoth(map, "info.footer", "info-footer", info.footer());
        putBoth(map, "sell.header", "sell-notify-header", sell.header());
        putBoth(map, "sell.line", "sell-notify-line", sell.line());
        putBoth(map, "sell.footer", "sell-notify-footer", sell.footer());
        return Map.copyOf(map);
    }

    private static void putBoth(Map<String, String> map, String dotted, String flat, @Nullable String value) {
        String v = nonNull(value);
        map.put(dotted, v);
        map.put(flat, v);
    }

    private static String nonNull(@Nullable String s) {
        return s != null ? s : "";
    }
}
