package com.aether.chests.config;

import com.aether.common.format.NumberFormatConfig;
import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.config.paper.ParticleSpec;
import com.aether.config.paper.SoundSpec;
import com.aether.database.DatabaseConfig;
import org.jetbrains.annotations.Nullable;

import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Declarative immutable schema for {@code config.yml}, bound and synchronized via {@code aether-config}.
 */
@Header({
        "AetherChests 主配置文件",
        "适配 Paper & Folia 1.21.4+ 现代化箱子插件",
        "内置价格表请查看 settings/prices.yml，箱子模板请查看 chests/ 目录"
})
@Version(value = 3, key = "config-version", autoBackup = true)
public record MainConfig(
        @Comment("插件默认语言（支持 zh_CN / en_US）")
        @Default("zh_CN")
        String locale,

        @Comment("命令名、别名与描述配置（修改主命令或别名后需重启服务器生效）")
        CommandSettings commands,

        @Comment("数据库存储配置（支持 SQLITE / MYSQL / MARIADB / POSTGRESQL）")
        DatabaseConfig database,

        @Comment("全局运行参数")
        GeneralSettings settings,

        @Comment("放置数量上限与世界过滤风控配置")
        PlacementLimitSettings limits,

        @Comment("第三方联动与保护钩子开关")
        HooksSettings hooks,

        @Comment("CraftEngine 软依赖联动配置（修改 enabled 后需重启服务器生效）")
        CraftEngineSettings craftengine,

        @Comment("PacketEvents 软依赖发包全息配置（未安装 PacketEvents 时自动禁用）")
        HologramSettings hologram,

        @Comment("链接箱配置")
        LinkedChestSettings linkedChest,

        @Comment("数字简化与货币格式配置（影响存储单元与售卖收益播报）")
        NumberFormatConfig numberFormat,

        @Comment("交互与事件音效配置（格式: 音效名;音源;音量;音调，设为 none 静音/保持原版）")
        SoundSettings sounds
) {

    public MainConfig(
            String locale,
            CommandSettings commands,
            DatabaseConfig database,
            GeneralSettings settings,
            PlacementLimitSettings limits,
            HooksSettings hooks,
            CraftEngineSettings craftengine,
            HologramSettings hologram,
            LinkedChestSettings linkedChest
    ) {
        this(locale, commands, database, settings, limits, hooks, craftengine, hologram, linkedChest, NumberFormatConfig.DEFAULT, SoundSettings.DEFAULT);
    }

    public MainConfig {
        if (locale == null || locale.isBlank()) { locale = "zh_CN"; }
        if (commands == null) { commands = CommandSettings.DEFAULT; }
        if (database == null) {
            database = DatabaseConfig.defaults("aetherchests", "SQLITE", "data/storage.db", 8);
        }
        if (settings == null) {
            settings = GeneralSettings.DEFAULT;
        }
        if (limits == null) {
            limits = PlacementLimitSettings.DEFAULT;
        }
        if (hooks == null) {
            hooks = HooksSettings.DEFAULT;
        }
        if (craftengine == null) {
            craftengine = CraftEngineSettings.DEFAULT;
        }
        if (hologram == null) {
            hologram = HologramSettings.DEFAULT;
        }
        if (linkedChest == null) {
            linkedChest = LinkedChestSettings.DEFAULT;
        }
        if (numberFormat == null) {
            numberFormat = DEFAULT_NUMBER_FORMAT;
        }
        if (sounds == null) {
            sounds = SoundSettings.DEFAULT;
        }
    }

    public static final NumberFormatConfig DEFAULT_NUMBER_FORMAT = new NumberFormatConfig(
            Locale.US,
            true,
            2,
            RoundingMode.HALF_UP,
            1_000L,
            NumberFormatConfig.DEFAULT_WESTERN_SUFFIXES,
            "",
            true,
            ""
    );

    public enum WorldFilterMode {
        BLACK_LIST,
        WHITE_LIST
    }

    public record CommandSettings(
            @Default("aetherchests") String primary,
            List<String> aliases,
            @Default("AetherChests management command") String description,
            @Range(min = 1, max = 65536, clamp = true)
            @Default("2304") int maxGiveAmount
    ) {
        public static final CommandSettings DEFAULT = new CommandSettings(
                "aetherchests", List.of("ac"), "AetherChests management command", 2304
        );

        public CommandSettings {
            primary = (primary == null || primary.isBlank()) ? "aetherchests" : primary.trim().toLowerCase(Locale.ROOT);
            aliases = aliases == null ? List.of("ac") : aliases.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .toList();
            description = (description == null || description.isBlank()) ? "AetherChests management command" : description;
            if (maxGiveAmount < 1) {
                maxGiveAmount = 2304;
            }
        }
    }

    public record PlacementLimitSettings(
            @Comment("世界过滤模式: BLACK_LIST / WHITE_LIST")
            @Default("BLACK_LIST") WorldFilterMode worldFilterMode,
            @Comment("禁止或仅允许放置特殊箱子的世界名称列表（忽略大小写）")
            List<String> worlds,
            @Comment("每名玩家全局最多可放置的特殊箱子总数（0 表示不限；可通过 aetherchests.bypass.limit 绕过）")
            @Range(min = 0, max = 100000, clamp = true)
            @Default("0") int maxPerPlayer,
            @Comment("单个区块内最多可放置的特殊箱子总数（0 表示不限）")
            @Range(min = 0, max = 4096, clamp = true)
            @Default("0") int maxPerChunk,
            @Comment("按箱子模板 ID 限制单名玩家放置上限（如 chunk_collector: 4）")
            Map<String, Integer> maxPerProfile
    ) {
        public static final PlacementLimitSettings DEFAULT = new PlacementLimitSettings(
                WorldFilterMode.BLACK_LIST, List.of(), 0, 0, Map.of()
        );

        public PlacementLimitSettings {
            if (worldFilterMode == null) worldFilterMode = WorldFilterMode.BLACK_LIST;
            worlds = worlds == null ? List.of() : List.copyOf(worlds);
            if (maxPerPlayer < 0) maxPerPlayer = 0;
            if (maxPerChunk < 0) maxPerChunk = 0;
            if (maxPerProfile == null || maxPerProfile.isEmpty()) {
                maxPerProfile = Map.of();
            } else {
                Map<String, Integer> norm = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> e : maxPerProfile.entrySet()) {
                    if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && e.getValue() > 0) {
                        norm.put(e.getKey().trim().toLowerCase(Locale.ROOT), e.getValue());
                    }
                }
                maxPerProfile = Collections.unmodifiableMap(norm);
            }
        }

        public boolean isWorldAllowed(String worldName) {
            if (worldName == null || worlds.isEmpty()) {
                return worldFilterMode == WorldFilterMode.BLACK_LIST;
            }
            boolean listed = false;
            for (String w : worlds) {
                if (w != null && w.equalsIgnoreCase(worldName)) {
                    listed = true;
                    break;
                }
            }
            return worldFilterMode == WorldFilterMode.WHITE_LIST ? listed : !listed;
        }

        public int maxForProfile(String profileId) {
            if (profileId == null || maxPerProfile.isEmpty()) {
                return 0;
            }
            return maxPerProfile.getOrDefault(profileId.toLowerCase(Locale.ROOT), 0);
        }
    }

    public record HooksSettings(
            @Comment("是否启用 Vault 经济存款联动")
            @Default("true") boolean vaultEnabled,
            @Comment("当 settings.sell-command 非空时，优先执行控制台命令而非 Vault 存款")
            @Default("false") boolean preferSellCommand,
            @Comment("是否启用领地/空岛防破坏保护校验")
            @Default("true") boolean protectionEnabled,
            @Comment("从保护探针中排除的第三方插件名称列表")
            List<String> excludedProtectionPlugins
    ) {
        public static final HooksSettings DEFAULT = new HooksSettings(true, false, true, List.of("CraftEngine"));

        public HooksSettings {
            excludedProtectionPlugins = excludedProtectionPlugins == null
                    ? List.of("CraftEngine")
                    : List.copyOf(excludedProtectionPlugins);
        }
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

    public enum BindTrigger {
        LEFT_CLICK,
        RIGHT_CLICK,
        SNEAK_LEFT_CLICK,
        SNEAK_RIGHT_CLICK,
        NONE
    }


    public record GeneralSettings(
            @Comment("吸取箱允许吸取的最大掉落物 pickupDelay（原版 32767 表示永久不可拾取）")
            @Range(min = 0, max = 32767, clamp = true)
            @Default("32767")
            int maxPickupDelay,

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
            boolean allowAdjacentSpecialChests,

            @Comment("破坏超大存储单元时每 tick 最多生成的掉落物品组数（用于防卡顿）")
            @Range(min = 1, max = 1024, clamp = true)
            @Default("64")
            int maxRawStacksPerTick,

            @Comment("是否免疫 TNT/苦力怕/床等爆炸破坏")
            @Default("false")
            boolean explodeProof,

            @Comment("是否免疫凋灵/末影人等实体方块破坏")
            @Default("false")
            boolean entityChangeProof,

            @Comment("是否免疫火焰烧毁")
            @Default("true")
            boolean fireProof,

            @Comment("创造模式破坏箱子时是否仍掉落内部存储的物品")
            @Default("false")
            boolean creativeDropsContents,

            @Comment("区块加载发现方块丢失时是否自动永久删除数据库记录（关闭可防止数据包加载异常导致丢数据）")
            @Default("false")
            boolean autoRemoveOrphans,

            @Comment("自动吸取掉落物时的粒子特效（格式: 粒子名;数量;偏移;速度，设为 none 禁用）")
            @Default("CLOUD;2;0.05;0.01")
            ParticleSpec suctionParticle,

            @Comment("自动售卖收益播报的最低累计金额门槛（低于此值继续累计暂不打扰）")
            @Range(min = 0.0, clamp = true)
            @Default("0.0")
            double minSellNotifyAmount,

            @Comment("单次售卖播报最多显示多少条物品明细")
            @Range(min = 1, max = 50, clamp = true)
            @Default("10")
            int maxSellNotifyLines,

            @Comment("破坏非空无限存储单元时是否需要潜行防误触（默认 false）")
            @Default("false")
            boolean requireSneakBreakNonEmptyStorage
    ) {
        public static final GeneralSettings DEFAULT = new GeneralSettings(
                32767, -1, 100, true, 10, 20, 5, "", 12000L, StackerProviderType.AUTO, true, true,
                64, false, false, true, false, false,
                ParticleSpec.simple("CLOUD", 2, 0.05, 0.01), 0.0, 10, false
        );

        public GeneralSettings(
                int maxPickupDelay,
                int maxStacksOnDrop,
                int explodeDropChance,
                boolean compactNumberFormat,
                int suctionIntervalTicks,
                int sellIntervalTicks,
                int particleIntervalTicks,
                String sellCommand,
                long sellNotifyIntervalTicks,
                StackerProviderType stackerProvider,
                boolean detailedSellNotifier,
                boolean allowAdjacentSpecialChests,
                int maxRawStacksPerTick,
                boolean explodeProof,
                boolean entityChangeProof,
                boolean fireProof,
                boolean creativeDropsContents,
                boolean autoRemoveOrphans
        ) {
            this(
                    maxPickupDelay, maxStacksOnDrop, explodeDropChance, compactNumberFormat,
                    suctionIntervalTicks, sellIntervalTicks, particleIntervalTicks,
                    sellCommand, sellNotifyIntervalTicks, stackerProvider, detailedSellNotifier, allowAdjacentSpecialChests,
                    maxRawStacksPerTick, explodeProof, entityChangeProof, fireProof, creativeDropsContents, autoRemoveOrphans,
                    DEFAULT.suctionParticle(), DEFAULT.minSellNotifyAmount(), DEFAULT.maxSellNotifyLines(), DEFAULT.requireSneakBreakNonEmptyStorage()
            );
        }

        public GeneralSettings {
            if (sellCommand == null) {
                sellCommand = "";
            }
            if (stackerProvider == null) {
                stackerProvider = StackerProviderType.AUTO;
            }
            if (maxRawStacksPerTick < 1) {
                maxRawStacksPerTick = 64;
            }
            if (suctionParticle == null) {
                suctionParticle = DEFAULT.suctionParticle();
            }
            if (minSellNotifyAmount < 0.0) {
                minSellNotifyAmount = 0.0;
            }
            if (maxSellNotifyLines < 1) {
                maxSellNotifyLines = 10;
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


    public record BoundItemTemplate(
            @Default("<gradient:#a855f7:#ec4899>链接箱</gradient> <dark_gray>(<green>已绑定</green>)")
            String name,
            List<String> lore,
            @Default("true")
            boolean glow,
            @Nullable String material,
            @Nullable String itemModel,
            @Nullable Integer customModelData
    ) {
        public static final BoundItemTemplate DEFAULT = new BoundItemTemplate(
                "<gradient:#a855f7:#ec4899>链接箱</gradient> <dark_gray>(<green>已绑定</green>)",
                List.of(
                        "<gray>父箱类型: <white>{parent_name}",
                        "<gray>父箱主人: <aqua>{owner}",
                        "<gray>父箱坐标: <yellow>{world} <gray>({x}, {y}, {z})",
                        "<gray>放置后将共享父箱存储与功能（外观与粒子依模板配置）"
                ),
                true,
                null,
                null,
                null
        );

        public BoundItemTemplate(String name, List<String> lore, boolean glow) {
            this(name, lore, glow, null, null, null);
        }

        public BoundItemTemplate {
            if (name == null) {
                name = DEFAULT.name();
            }
            lore = lore != null ? List.copyOf(lore) : List.of();
            material = (material != null && !material.isBlank()) ? material.trim() : null;
            itemModel = (itemModel != null && !itemModel.isBlank()) ? itemModel.trim() : null;
        }
    }

    public record LinkedChestSettings(
            @Comment("父箱子被破坏时子链接箱的处理方式: INVALIDATE / DESTROY")
            @Default("INVALIDATE")
            LinkedChestBreakAction onParentBreak,

            @Comment("是否仅允许父箱主人左键绑定/克隆链接箱")
            @Default("true")
            boolean ownerOnlyBind,

            @Comment("左键绑定/克隆时是否同时校验父箱所在领地/空岛的容器访问权限")
            @Default("true")
            boolean requireParentContainerPermission,

            @Comment("是否仅允许父箱主人放置已绑定的链接箱")
            @Default("true")
            boolean ownerOnlyPlace,

            @Comment("单个父箱允许绑定的最大子链接箱数量（0 表示不限）")
            @Range(min = 0, max = 10000, clamp = true)
            @Default("0")
            int maxChildrenPerParent,

            @Comment("子链接箱与父箱之间的最大允许距离（单位：方块，0 表示不限）")
            @Range(min = 0, max = 1000000, clamp = true)
            @Default("0")
            int maxDistance,

            @Comment("是否允许跨世界/跨维度放置子链接箱")
            @Default("true")
            boolean allowCrossWorld,

            @Comment("on-parent-break 为 DESTROY 时，自动销毁的子链接箱是否掉落未绑定物品")
            @Default("true")
            boolean dropOnDestroy,

            @Comment("左键绑定父箱后，手中已绑定链接箱物品的名称、Lore 与发光配置（支持 {parent_name} {owner} {parent_owner} {world} {x} {y} {z}）")
            BoundItemTemplate boundItem,

            @Comment("触发绑定父箱的操作方式: LEFT_CLICK / RIGHT_CLICK / SNEAK_LEFT_CLICK / SNEAK_RIGHT_CLICK / NONE")
            @Default("LEFT_CLICK")
            BindTrigger bindTrigger,

            @Comment("手持有链接物品触发解绑的操作方式: SNEAK_LEFT_CLICK / LEFT_CLICK / RIGHT_CLICK / SNEAK_RIGHT_CLICK / NONE")
            @Default("NONE")
            BindTrigger unbindTrigger,

            @Comment("是否允许对已绑定链接箱重新指向其他父箱（需配合 bindTrigger 或 unbindTrigger 使用）")
            @Default("true")
            boolean allowRebind
    ) {
        public static final LinkedChestSettings DEFAULT = new LinkedChestSettings(
                LinkedChestBreakAction.INVALIDATE, true, true, true, 0, 0, true, true, BoundItemTemplate.DEFAULT,
                BindTrigger.LEFT_CLICK, BindTrigger.NONE, true
        );

        public LinkedChestSettings(
                LinkedChestBreakAction onParentBreak,
                boolean ownerOnlyBind,
                boolean requireParentContainerPermission,
                boolean ownerOnlyPlace,
                int maxChildrenPerParent,
                int maxDistance,
                boolean allowCrossWorld,
                boolean dropOnDestroy,
                BoundItemTemplate boundItem
        ) {
            this(onParentBreak, ownerOnlyBind, requireParentContainerPermission, ownerOnlyPlace,
                    maxChildrenPerParent, maxDistance, allowCrossWorld, dropOnDestroy, boundItem,
                    BindTrigger.LEFT_CLICK, BindTrigger.NONE, true);
        }

        public LinkedChestSettings {
            if (onParentBreak == null) {
                onParentBreak = LinkedChestBreakAction.INVALIDATE;
            }
            if (maxChildrenPerParent < 0) {
                maxChildrenPerParent = 0;
            }
            if (maxDistance < 0) {
                maxDistance = 0;
            }
            if (boundItem == null) {
                boundItem = BoundItemTemplate.DEFAULT;
            }
            if (bindTrigger == null) {
                bindTrigger = BindTrigger.LEFT_CLICK;
            }
            if (unbindTrigger == null) {
                unbindTrigger = BindTrigger.NONE;
            }
        }
    }

    public record SoundSettings(
            @Default("none") SoundSpec chestPlace,
            @Default("none") SoundSpec chestBreak,
            @Default("entity.experience_orb.pickup;PLAYER;0.8;1.2") SoundSpec linkBind,
            @Default("block.lever.click;PLAYER;0.8;0.8") SoundSpec linkUnbind,
            @Default("none") SoundSpec storageDeposit,
            @Default("none") SoundSpec storageWithdraw,
            @Default("entity.villager.no;PLAYER;0.7;1.0") SoundSpec storageWrongItem,
            @Default("block.note_block.bass;PLAYER;0.7;0.8") SoundSpec storageFull,
            @Default("ui.button.click;PLAYER;0.6;1.2") SoundSpec pageTurn,
            @Default("none") SoundSpec autoSell,
            @Default("none") SoundSpec chestOpen,
            @Default("none") SoundSpec chestClose
    ) {
        public static final SoundSettings DEFAULT = new SoundSettings(
                SoundSpec.NONE,
                SoundSpec.NONE,
                SoundSpec.parse("entity.experience_orb.pickup;PLAYER;0.8;1.2"),
                SoundSpec.parse("block.lever.click;PLAYER;0.8;0.8"),
                SoundSpec.NONE,
                SoundSpec.NONE,
                SoundSpec.parse("entity.villager.no;PLAYER;0.7;1.0"),
                SoundSpec.parse("block.note_block.bass;PLAYER;0.7;0.8"),
                SoundSpec.parse("ui.button.click;PLAYER;0.6;1.2"),
                SoundSpec.NONE,
                SoundSpec.NONE,
                SoundSpec.NONE
        );

        public SoundSettings {
            if (chestPlace == null) chestPlace = SoundSpec.NONE;
            if (chestBreak == null) chestBreak = SoundSpec.NONE;
            if (linkBind == null) linkBind = DEFAULT.linkBind();
            if (linkUnbind == null) linkUnbind = DEFAULT.linkUnbind();
            if (storageDeposit == null) storageDeposit = SoundSpec.NONE;
            if (storageWithdraw == null) storageWithdraw = SoundSpec.NONE;
            if (storageWrongItem == null) storageWrongItem = DEFAULT.storageWrongItem();
            if (storageFull == null) storageFull = DEFAULT.storageFull();
            if (pageTurn == null) pageTurn = DEFAULT.pageTurn();
            if (autoSell == null) autoSell = SoundSpec.NONE;
            if (chestOpen == null) chestOpen = SoundSpec.NONE;
            if (chestClose == null) chestClose = SoundSpec.NONE;
        }
    }
}
