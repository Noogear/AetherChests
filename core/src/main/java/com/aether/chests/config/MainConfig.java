package com.aether.chests.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Key;
import com.aether.config.annotation.NonBlank;
import com.aether.config.annotation.PostLoad;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import org.bukkit.Bukkit;
import org.bukkit.Material;

import java.util.List;

/**
 * Declarative immutable schema for {@code config.yml}, bound and synchronized via {@code aether-config}.
 */
@Header({
        "AetherChests 主配置文件",
        "适配 Paper & Folia 1.21.4+ 现代化箱子插件",
        "内置价格表请查看 settings/prices.yml，箱子模板请查看 chests/ 目录"
})
@Version(value = 1, key = "config-version", autoBackup = true)
public record MainConfig(
        @Comment("数据库存储配置（支持 SQLITE / MYSQL / MARIADB）")
        @Default("zh_CN")
        String locale,

        DatabaseSettings database,

        @Comment("全局运行参数")
        GeneralSettings settings,

        @Comment("CraftEngine 软依赖联动配置（修改 enabled 后需重启服务器生效）")
        CraftEngineSettings craftengine,

        @Comment("PacketEvents 软依赖发包全息配置（未安装 PacketEvents 时自动禁用）")
        HologramSettings hologram,

        @Key("storage-unit-gui")
        @Comment("无限存储单元 5 格漏斗界面显示配置（支持 MiniMessage 与占位符）")
        StorageUnitGuiSettings storageUnitGui,

        @Key("linked-chest")
        @Comment("链接箱配置")
        LinkedChestSettings linkedChest
) {

    public MainConfig {
        if (locale == null || locale.isBlank()) { locale = "zh_CN"; }
        if (database == null) {
            database = DatabaseSettings.DEFAULT;
        }
        if (settings == null) {
            settings = GeneralSettings.DEFAULT;
        }
        if (craftengine == null) {
            craftengine = CraftEngineSettings.DEFAULT;
        }
        if (hologram == null) {
            hologram = HologramSettings.DEFAULT;
        }
        if (storageUnitGui == null) {
            storageUnitGui = new StorageUnitGuiSettings(new EmptyDisplayItem(), new FilledDisplayItem());
        }
        if (linkedChest == null) {
            linkedChest = new LinkedChestSettings();
        }
    }

    public enum DatabaseType {
        SQLITE,
        MYSQL,
        MARIADB
    }

    public enum StackerProviderType {
        AUTO,
        ROSESTACKER,
        DEFAULT
    }

    public enum LinkedChestBreakAction {
        INVALIDATE,
        DESTROY
    }

    public record DatabaseSettings(
            @Comment("支持: SQLITE / MYSQL / MARIADB")
            @Default("SQLITE")
            DatabaseType type,

            @NonBlank
            @Default("localhost")
            String host,

            @Range(min = 1, max = 65535, clamp = true)
            @Default("3306")
            int port,

            @NonBlank
            @Default("aetherchests")
            String database,

            @NonBlank
            @Default("root")
            String username,

            @Default("password")
            String password,

            @Default("aether_")
            String tablePrefix,

            @Default("false")
            boolean useSsl,

            @Default("true")
            boolean allowPublicKeyRetrieval,

            @Range(min = 1, max = 64, clamp = true)
            @Default("8")
            int maxPoolSize,

            @Comment("定时异步保存间隔（单位：tick，1200 ticks = 60 秒；设为 0 则仅在区块卸载和关服时保存）")
            @Range(min = 0, clamp = true)
            @Default("1200")
            long autoSaveIntervalTicks,

            @Comment("是否自动删除所在世界已不存在的数据记录")
            @Default("false")
            boolean deleteInvalidWorld
    ) {
        public String prefix() { return tablePrefix; }

        public static final DatabaseSettings DEFAULT = new DatabaseSettings(
                DatabaseType.SQLITE,
                "localhost",
                3306,
                "aetherchests",
                "root",
                "password",
                "aether_",
                false,
                true,
                8,
                1200L,
                false
        );

        public DatabaseSettings {
            if (type == null) {
                type = DatabaseType.SQLITE;
            }
            if (host == null || host.isBlank()) {
                host = "localhost";
            }
            if (database == null || database.isBlank()) {
                database = "aetherchests";
            }
            if (username == null || username.isBlank()) {
                username = "root";
            }
            if (password == null) {
                password = "password";
            }
            if (tablePrefix == null) {
                tablePrefix = "aether_";
            }
        }
    }

    public record GeneralSettings(
            @Comment("吸取箱允许吸取的最大掉落物 pickupDelay（原版 32767 表示永久不可拾取）")
            @Range(min = 0, max = 32767, clamp = true)
            @Default("32767")
            int maximumPickupDelay,

            @Comment("破坏无限存储单元时最多掉落多少组物品（-1 表示全部掉落，0 表示不掉落）")
            @Range(min = -1, clamp = true)
            @Default("-1")
            int maxStacksOnDrop,

            @Comment("箱子被爆炸摧毁时，箱子物品本身掉落的概率（0~100）")
            @Range(min = 0, max = 100, clamp = true)
            @Default("100")
            int explodeDropChance,

            @Comment("数字缩写格式（统一应用于存储单元展示与售卖收益播报）")
            @Default("true")
            boolean compactNumberFormat,

            @Comment("周期任务冷却间隔（单位：tick；默认 10 ticks = 0.5 秒）")
            @Range(min = 1, max = 72000, clamp = true)
            @Default("10")
            int suctionIntervalTicks,

            @Range(min = 1, max = 72000, clamp = true)
            @Default("20")
            int sellIntervalTicks,

            @Range(min = 1, max = 72000, clamp = true)
            @Default("5")
            int particleIntervalTicks,

            @Comment("外部经济插件不支持或留空时的控制台售卖命令回退（支持 {player-name} 与 {price}，留空禁用）")
            @Default("")
            String sellCommand,

            @Comment("售卖收益汇总播报间隔（单位：tick，12000 ticks = 10 分钟；设为 0 则禁用）")
            @Range(min = 0, clamp = true)
            @Default("12000")
            long sellNotifyIntervalTicks,

            @Comment("物品堆叠插件联动（AUTO / DEFAULT / ROSESTACKER）")
            @Default("AUTO")
            StackerProviderType stackerProvider,

            @Comment("是否在售卖播报中包含逐项售出物品明细")
            @Default("true")
            boolean detailedSellNotifier,

            @Comment("是否允许在任意特殊箱子的六个邻格内再放置特殊箱子")
            @Default("true")
            boolean allowAdjacentSpecialChests
    ) {
        public static final GeneralSettings DEFAULT = new GeneralSettings(
                32767, -1, 100, true, 10, 20, 5, "", 12000L, StackerProviderType.AUTO, true, true
        );

        public GeneralSettings {
            if (sellCommand == null) {
                sellCommand = "";
            }
            if (stackerProvider == null) {
                stackerProvider = StackerProviderType.AUTO;
            }
        }
    }

    public record CraftEngineSettings(
            @Default("true")
            boolean enabled
    ) {
        public static final CraftEngineSettings DEFAULT = new CraftEngineSettings(true);
    }

    public record HologramSettings(
            @Default("true")
            boolean enabled,

            @Comment("统一可见距离（单位：方块）")
            @Range(min = 2.0, max = 128.0, clamp = true)
            @Default("24.0")
            double viewDistance,

            @Comment("玩家视野追踪扫描间隔（单位：tick）")
            @Range(min = 1, max = 1200, clamp = true)
            @Default("10")
            int scanIntervalTicks,

            @Comment("箱子模板未单独配置 refresh-interval-ticks 时的默认刷新周期（单位：tick）")
            @Range(min = 0, max = 72000, clamp = true)
            @Default("20")
            long defaultRefreshIntervalTicks,

            @Comment("售卖箱最近销售额统计窗口（单位：秒）")
            @Range(min = 10, max = 86400, clamp = true)
            @Default("600")
            int salesWindowSeconds,

            @Comment("Display 实体客户端平滑插值时长（单位：tick，0 为禁用）")
            @Range(min = 0, max = 40, clamp = true)
            @Default("2")
            int interpolationTicks
    ) {
        public static final HologramSettings DEFAULT = new HologramSettings(true, 24.0, 10, 20L, 600, 2);

        public HologramSettings {
            viewDistance = Math.max(2.0, viewDistance);
            scanIntervalTicks = Math.max(1, scanIntervalTicks);
            defaultRefreshIntervalTicks = Math.max(0L, defaultRefreshIntervalTicks);
            salesWindowSeconds = Math.max(10, salesWindowSeconds);
            interpolationTicks = Math.max(0, interpolationTicks);
        }

        public double viewDistanceSq() {
            return viewDistance * viewDistance;
        }

        public int chunkRadius() {
            return Math.max(1, (int) Math.ceil(viewDistance / 16.0));
        }

        public long salesWindowMillis() {
            return (long) salesWindowSeconds * 1000L;
        }
    }

    public record StorageUnitGuiSettings(
            @Key("empty-display-item")
            EmptyDisplayItem emptyDisplayItem,

            @Key("filled-display-item")
            FilledDisplayItem filledDisplayItem
    ) {
        public StorageUnitGuiSettings {
            if (emptyDisplayItem == null) {
                emptyDisplayItem = new EmptyDisplayItem();
            }
            if (filledDisplayItem == null) {
                filledDisplayItem = new FilledDisplayItem();
            }
        }

        public Material emptyMaterial() {
            return emptyDisplayItem.material();
        }

        public String emptyName() {
            return emptyDisplayItem.name();
        }

        public List<String> emptyLore() {
            return emptyDisplayItem.lore();
        }

        public String filledName() {
            return filledDisplayItem.name();
        }

        public List<String> filledLore() {
            return filledDisplayItem.lore();
        }
    }

    public static final class EmptyDisplayItem {
        private static final String DEFAULT_NAME = "<gray>空存储单元";
        private static final List<String> DEFAULT_LORE = List.of(
                "<dark_gray>────────────────────",
                "<gray>当前状态: <yellow>未绑定物品",
                "<gray>已存数量: <white>0 <gray>/ <aqua>{max_amount}</aqua>",
                "<dark_gray>────────────────────",
                "<green>▶ 点击中间格或 Shift+点击背包物品存入"
        );

        @Default("BLACK_STAINED_GLASS_PANE")
        private Material material = Material.BLACK_STAINED_GLASS_PANE;

        @Default(DEFAULT_NAME)
        private String name = DEFAULT_NAME;

        private List<String> lore = DEFAULT_LORE;

        @PostLoad
        void validateAndFreeze(ConfigDiagnostics diagnostics) {
            if (material == null || (Bukkit.getServer() != null && !material.isItem())) {
                if (diagnostics != null) {
                    diagnostics.warn(
                            DiagnosticCategory.VALIDATION,
                            SourceSpan.UNKNOWN,
                            "storage-unit-gui.empty-display-item.material",
                            "Unsupported GUI item material '" + material + "', falling back to BLACK_STAINED_GLASS_PANE."
                    );
                }
                material = Material.BLACK_STAINED_GLASS_PANE;
            }
            if (name == null) {
                name = DEFAULT_NAME;
            }
            lore = lore == null ? List.of() : List.copyOf(lore);
        }

        public Material material() {
            return material;
        }

        public String name() {
            return name;
        }

        public List<String> lore() {
            return lore;
        }
    }

    public static final class FilledDisplayItem {
        private static final String DEFAULT_NAME = "<aqua>{item_name} <dark_gray>| <gold>存储单元";
        private static final List<String> DEFAULT_LORE = List.of(
                "<dark_gray>────────────────────",
                "<gray>精确数量: <gold>{amount_exact}",
                "<gray>简写数量: <yellow>{amount_formatted}",
                "<gray>存储上限: <aqua>{max_amount}",
                "<dark_gray>────────────────────",
                "<green>▶ 左键空手点中间格: <white>取出 1 组",
                "<green>▶ 右键空手点中间格: <white>取出 1 个",
                "<green>▶ Shift+点击中间格: <white>直接取出至背包",
                "<green>▶ 拿着物品点击中间格: <white>存入 (右键存1个)",
                "<green>▶ Shift+点击背包同类物品: <white>批量存入"
        );

        @Default(DEFAULT_NAME)
        private String name = DEFAULT_NAME;

        private List<String> lore = DEFAULT_LORE;

        @PostLoad
        void freeze() {
            if (name == null) {
                name = DEFAULT_NAME;
            }
            lore = lore == null ? List.of() : List.copyOf(lore);
        }

        public String name() {
            return name;
        }

        public List<String> lore() {
            return lore;
        }
    }

    public static final class LinkedChestSettings {
        private static final String DEFAULT_BOUND_NAME =
                "<gradient:#a855f7:#ec4899><bold>链接箱</bold></gradient> <dark_gray>(<green>已绑定</green>)";
        private static final List<String> DEFAULT_BOUND_LORE = List.of(
                "<gray>父箱类型: <white>{parent_name}",
                "<gray>父箱主人: <aqua>{owner}",
                "<gray>父箱坐标: <yellow>{world} <gray>({x}, {y}, {z})",
                "<gray>放置后将共享父箱存储与功能（外观与粒子依模板配置）"
        );

        @Comment("父箱子被破坏时子链接箱的处理方式: INVALIDATE / DESTROY")
        @Default("INVALIDATE")
        private LinkedChestBreakAction onParentBreak = LinkedChestBreakAction.INVALIDATE;

        @Comment("是否仅允许父箱主人左键绑定/克隆链接箱")
        @Default("true")
        private boolean ownerOnlyBind = true;

        @Comment("左键绑定/克隆时是否同时校验父箱所在领地/空岛的容器访问权限")
        @Default("true")
        private boolean requireParentContainerPermission = true;

        @Comment("是否仅允许父箱主人放置已绑定的链接箱")
        @Default("true")
        private boolean ownerOnlyPlace = true;

        @Default(DEFAULT_BOUND_NAME)
        private String boundItemName = DEFAULT_BOUND_NAME;

        private List<String> boundItemLore = DEFAULT_BOUND_LORE;

        @PostLoad
        void freeze() {
            if (onParentBreak == null) {
                onParentBreak = LinkedChestBreakAction.INVALIDATE;
            }
            if (boundItemName == null) {
                boundItemName = DEFAULT_BOUND_NAME;
            }
            boundItemLore = boundItemLore == null ? List.of() : List.copyOf(boundItemLore);
        }

        public LinkedChestBreakAction onParentBreak() {
            return onParentBreak;
        }

        public boolean ownerOnlyBind() {
            return ownerOnlyBind;
        }

        public boolean requireParentContainerPermission() {
            return requireParentContainerPermission;
        }

        public boolean ownerOnlyPlace() {
            return ownerOnlyPlace;
        }

        public String boundItemName() {
            return boundItemName;
        }

        public List<String> boundItemLore() {
            return boundItemLore;
        }
    }
}
