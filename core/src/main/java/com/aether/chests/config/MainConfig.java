package com.aether.chests.config;

import com.aether.common.format.NumberFormatConfig;
import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.text.ParticleSpec;
import com.aether.text.SoundSpec;
import com.aether.database.DatabaseConfig;
import com.aether.protection.ProbeMode;
import com.aether.protection.ProbePolicy;
import com.aether.protection.ProtectionConfig;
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
        "适配 Paper & Folia 26.3+ 的无限存储单元、自动吸取、自动售卖与链接箱插件",
        "内置售卖价格表请查看 settings/prices.yml，箱子模板请查看 chests/ 目录"
})
@Version(value = 4, key = "config-version", autoBackup = true)
public record MainConfig(
        @Comment("插件默认语言（内置 zh_CN / en_US，也可在 lang/ 目录放入自定义语言文件，填写不含 .yml 的文件名）")
        @Default("zh_CN")
        String locale,

        @Comment("命令名称、别名与发箱上限配置（修改 primary 或 aliases 后需重启服务器生效）")
        CommandSettings commands,

        @Comment("数据库存储配置（单服推荐默认 SQLite；跨服或大型服可改用 MySQL/MariaDB/PostgreSQL；修改类型或连接参数后需重启生效）")
        DatabaseConfig database,

        @Comment("全局运行参数")
        GeneralSettings settings,

        @Comment("放置数量上限与世界过滤风控")
        PlacementLimitSettings limits,

        @Comment("第三方联动开关")
        HooksSettings hooks,

        @Comment("领地与空岛保护兼容检测配置（自动兼容主流领地/空岛插件，防止玩家在无权区域操作箱子）")
        ProtectionConfig protection,

        @Comment("CraftEngine 软依赖联动配置（修改 enabled 后需重启服务器生效）")
        CraftEngineSettings craftengine,

        @Comment("悬浮全息文字配置（需安装 PacketEvents 插件，未安装时自动关闭）")
        HologramSettings hologram,

        @Comment("链接箱配置")
        LinkedChestSettings linkedChest,

        @Comment({
                "数字简写与货币格式配置（统一应用于全息文字、界面与售卖收益播报；一旦自定义修改本节点任意项，将优先替代 settings.compact-number-format）",
                "中文万/亿单位示例：locale 设为 \"zh_CN\"，compact-step 设为 10000，compact-suffixes 设为 [\"\", \"万\", \"亿\", \"兆\", \"京\"]，currency-symbol 设为 \"¥\""
        })
        NumberFormatConfig numberFormat,

        @Comment({
                "交互与事件音效配置（格式：音效名;音源;音量;音调，也可简写为 音效名;音量;音调；设为 none 静音或保留原版声音）",
                "可用音源：MASTER / MUSIC / RECORD / WEATHER / BLOCK / HOSTILE / NEUTRAL / PLAYER / AMBIENT / VOICE；音量 >= 0.0，音调 0.0~2.0"
        })
        SoundSettings sounds
) {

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
        if (protection == null) {
            protection = DEFAULT_PROTECTION;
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

    public static final ProtectionConfig DEFAULT_PROTECTION = new ProtectionConfig(
            true,
            ProbeMode.BREAK,
            ProbePolicy.ANY_ALLOW,
            List.of(),
            List.of(),
            true,
            30,
            false,
            List.of("CraftEngine")
    );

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
            @Comment("主命令名称（修改后需重启服务器生效）")
            @Default("aetherchests") String primary,
            @Comment("命令别名列表（修改后需重启服务器生效）")
            List<String> aliases,
            @Comment("命令帮助中显示的描述文本")
            @Default("AetherChests management command") String description,
            @Comment("单次 give 命令最多可给予的箱子数量（范围 1~65536）")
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
            @Comment("世界过滤模式：BLACK_LIST（列表内世界禁止放置）/ WHITE_LIST（仅列表内世界允许放置）")
            @Default("BLACK_LIST") WorldFilterMode worldFilterMode,
            @Comment("世界过滤生效的世界名称列表（忽略大小写）")
            List<String> worlds,
            @Comment("每名玩家全局最多可放置的特殊箱子总数（0 表示不限；拥有 aetherchests.bypass.limit 权限可绕过，也可通过 aetherchests.limit.<数量> 单独提升）")
            @Range(min = 0, max = 100000, clamp = true)
            @Default("0") int maxPerPlayer,
            @Comment("单个区块内最多可放置的特殊箱子总数（0 表示不限）")
            @Range(min = 0, max = 4096, clamp = true)
            @Default("0") int maxPerChunk,
            @Comment("单个领地/空岛内最多可放置的特殊箱子总数（0 表示不限；安装 AetherSky 时优先读取空岛升级树动态配额）")
            @Range(min = 0, max = 100000, clamp = true)
            @Default("0") int maxPerRegion,
            @Comment("按箱子模板 ID 限制单名玩家的放置上限（0 或省略不限，示例：chunk_collector: 4）")
            Map<String, Integer> maxPerProfile,
            @Comment("按权限节点覆盖玩家全局放置上限（同时支持 aetherchests.limit.<数量> 数值权限节点，示例：\"aetherchests.vip\": 32）")
            Map<String, Integer> groups
    ) {
        public static final PlacementLimitSettings DEFAULT = new PlacementLimitSettings(
                WorldFilterMode.BLACK_LIST, List.of(), 0, 0, 0, Map.of(), Map.of()
        );

        public PlacementLimitSettings {
            if (worldFilterMode == null) worldFilterMode = WorldFilterMode.BLACK_LIST;
            worlds = worlds == null ? List.of() : List.copyOf(worlds);
            if (maxPerPlayer < 0) maxPerPlayer = 0;
            if (maxPerChunk < 0) maxPerChunk = 0;
            if (maxPerRegion < 0) maxPerRegion = 0;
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
            if (groups == null || groups.isEmpty()) {
                groups = Map.of();
            } else {
                Map<String, Integer> norm = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> e : groups.entrySet()) {
                    if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && e.getValue() > 0) {
                        norm.put(e.getKey().trim(), e.getValue());
                    }
                }
                groups = Collections.unmodifiableMap(norm);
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
            @Comment("是否启用 Vault 经济插件联动（将自动售卖收益存入玩家账户）")
            @Default("true") boolean vaultEnabled,
            @Comment("当 settings.sell-command 非空时，是否优先执行控制台命令发奖而非通过 Vault 入账")
            @Default("false") boolean preferSellCommand,
            @Comment("是否注册 PlaceholderAPI 扩展变量（%aetherchests_*%）")
            @Default("true") boolean placeholderApiEnabled,
            @Comment("是否在消息、界面与悬浮全息文字中解析外部 PlaceholderAPI 变量（%...%）")
            @Default("true") boolean parseExternalPlaceholders
    ) {
        public static final HooksSettings DEFAULT = new HooksSettings(true, false, true, true);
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
            @Comment("吸取箱允许吸取的最大掉落物拾取延迟（tick，原版 32767 表示永久不可拾取，设 32766 可跳过展示用掉落物）")
            @Range(min = 0, max = 32767, clamp = true)
            @Default("32767")
            int maxPickupDelay,

            @Comment("破坏无限存储单元时最多掉落多少组物品（-1 表示全部掉落，0 表示不掉落）")
            @Range(min = -1, clamp = true)
            @Default("-1")
            int maxStacksOnDrop,

            @Comment("箱子被爆炸摧毁时，箱子物品本身掉落的概率（0~100；仅在 explode-proof 为 false 时生效）")
            @Range(min = 0, max = 100, clamp = true)
            @Default("100")
            int explodeDropChance,

            @Comment("是否启用数字简写（如 1.2K，应用于存储单元展示与售卖收益播报；当 number-format 节点被自定义修改时，以 number-format 为准）")
            @Default("true")
            boolean compactNumberFormat,

            @Comment("自动吸取箱默认扫描间隔（单位：tick；默认 10 ticks = 0.5 秒，可在箱子模板单独覆盖）")
            @Range(min = 1, max = 72000, clamp = true)
            @Default("10")
            int suctionIntervalTicks,

            @Comment("自动售卖箱默认扫描售卖间隔（单位：tick；默认 20 ticks = 1 秒，可在箱子模板单独覆盖）")
            @Range(min = 1, max = 72000, clamp = true)
            @Default("20")
            int sellIntervalTicks,

            @Comment("箱子待机粒子特效刷新间隔（单位：tick；数值越大越省性能）")
            @Range(min = 1, max = 72000, clamp = true)
            @Default("5")
            int particleIntervalTicks,

            @Comment({
                    "控制台售卖发奖命令（无外部经济插件时作为回退，或在 hooks.prefer-sell-command 为 true / 售卖箱 deposit-method 为 COMMAND 时使用；留空禁用）",
                    "支持占位符：{player-name}, {player-uuid}, {price}, {item}, {amount}, {chest-id}, {world}, {x}, {y}, {z}"
            })
            @Default("")
            String sellCommand,

            @Comment("售卖收益汇总播报间隔（单位：tick，12000 ticks = 10 分钟；设为 0 则禁用）")
            @Range(min = 0, clamp = true)
            @Default("12000")
            long sellNotifyIntervalTicks,

            @Comment("物品堆叠插件联动：AUTO = 自动检测并启用 RoseStacker（未安装则用原版）/ DEFAULT = 仅使用原版堆叠 / ROSESTACKER = 强制启用 RoseStacker")
            @Default("AUTO")
            StackerProviderType stackerProvider,

            @Comment("是否在售卖播报中包含逐项售出物品明细")
            @Default("true")
            boolean detailedSellNotifier,

            @Comment("是否允许在任意特殊箱子的六个邻格（上、下、前、后、左、右）内再放置特殊箱子（true 允许紧邻摆放且仍阻止合并大箱子；false 禁止紧邻放置）")
            @Default("true")
            boolean allowAdjacentSpecialChests,

            @Comment("破坏超大存储单元时每 tick 最多生成的掉落物品组数（用于防卡顿）")
            @Range(min = 1, max = 1024, clamp = true)
            @Default("64")
            int maxRawStacksPerTick,

            @Comment("是否免疫 TNT/苦力怕/床等爆炸破坏（设为 true 时 explode-drop-chance 不生效）")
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

            @Comment("自动吸取掉落物时的粒子特效（格式：粒子名;数量;偏移;速度，设为 none 禁用）")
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

            @Comment("破坏非空无限存储单元时是否需要潜行（Shift）防误触")
            @Default("false")
            boolean requireSneakBreakNonEmptyStorage
    ) {
        public static final GeneralSettings DEFAULT = new GeneralSettings(
                32767, -1, 100, true, 10, 20, 5, "", 12000L, StackerProviderType.AUTO, true, true,
                64, false, false, true, false,
                ParticleSpec.simple("CLOUD", 2, 0.05, 0.01), 0.0, 10, false
        );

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
            @Comment("是否启用 CraftEngine 自定义物品与自定义方块联动（修改后需重启服务器生效）")
            @Default("true")
            boolean enabled
    ) {
        public static final CraftEngineSettings DEFAULT = new CraftEngineSettings(true);
    }

    public record HologramSettings(
            @Comment("是否启用悬浮全息文字（需安装 PacketEvents 插件，未安装时自动关闭）")
            @Default("true")
            boolean enabled,

            @Comment("默认可见距离（单位：方块；可在各箱子模板的 visuals.hologram.view-distance 单独覆盖）")
            @Range(min = 2.0, max = 128.0, clamp = true)
            @Default("24.0")
            double viewDistance,

            @Comment("玩家视野追踪扫描间隔（单位：tick，默认 10 ticks = 0.5 秒）")
            @Range(min = 1, max = 1200, clamp = true)
            @Default("10")
            int scanIntervalTicks,

            @Comment("箱子模板未单独配置 refresh-interval-ticks 时的默认刷新周期（单位：tick，默认 20 ticks = 1 秒）")
            @Range(min = 0, max = 72000, clamp = true)
            @Default("20")
            long defaultRefreshIntervalTicks,

            @Comment("售卖箱最近销售额统计窗口（单位：秒，默认 600 秒 = 10 分钟）")
            @Range(min = 10, max = 86400, clamp = true)
            @Default("600")
            int salesWindowSeconds,

            @Comment("全息文字位置/内容变化的平滑过渡时长（tick，0 为禁用）")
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


    public record BoundModelData(
            List<Float> floats,
            List<Boolean> flags,
            List<String> strings,
            List<Integer> colors
    ) {
        public BoundModelData {
            floats = floats == null ? List.of() : List.copyOf(floats);
            flags = flags == null ? List.of() : List.copyOf(flags);
            strings = strings == null ? List.of() : List.copyOf(strings);
            colors = colors == null ? List.of() : List.copyOf(colors);
        }

        public boolean isEmpty() {
            return floats.isEmpty() && flags.isEmpty() && strings.isEmpty() && colors.isEmpty();
        }
    }

    public record BoundItemTemplate(
            @Comment("已绑定状态下的物品名称")
            @Default("<gradient:#a855f7:#ec4899>链接箱</gradient> <dark_gray>(<green>已绑定</green>)")
            String name,
            @Comment("已绑定状态下的物品 Lore 描述")
            List<String> lore,
            @Comment("是否附加附魔发光效果")
            @Default("true")
            boolean glow,
            @Comment("可选定制绑定态手持材质（留空继承原物品材质）")
            @Nullable String material,
            @Comment("可选定制绑定态物品模型（留空继承原物品模型）")
            @Nullable String itemModel,
            @Comment("可选定制绑定态自定义模型值（留空继承原物品设置）")
            @Nullable BoundModelData customModelData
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
            @Comment("父箱子被破坏时子链接箱的处理方式：INVALIDATE（原地失效）/ DESTROY（同步销毁）")
            @Default("INVALIDATE")
            LinkedChestBreakAction onParentBreak,

            @Comment("是否仅允许父箱主人绑定/克隆链接箱（操作方式由 bind-trigger 决定；拥有 aetherchests.bypass.owner 权限的管理员可绕过）")
            @Default("true")
            boolean ownerOnlyBind,

            @Comment("绑定/克隆链接箱时，是否同时校验父箱所在领地/空岛的容器访问权限（防失去领地权限后继续克隆）")
            @Default("true")
            boolean requireParentContainerPermission,

            @Comment("是否仅允许父箱主人放置已绑定的链接箱（与目标地点领地/空岛建造权限同时生效）")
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

            @Comment("仅当 on-parent-break 为 DESTROY 时生效：自动销毁的子链接箱是否掉落未绑定物品")
            @Default("true")
            boolean dropOnDestroy,

            @Comment("绑定父箱后（由 bind-trigger 触发），手中已绑定链接箱物品的展示配置（支持 {parent_name} {owner} {parent_owner} {world} {x} {y} {z}）")
            BoundItemTemplate boundItem,

            @Comment("手持链接箱点击父箱触发绑定的操作方式：LEFT_CLICK / RIGHT_CLICK / SNEAK_LEFT_CLICK / SNEAK_RIGHT_CLICK / NONE")
            @Default("LEFT_CLICK")
            BindTrigger bindTrigger,

            @Comment("手持已绑定链接箱触发解绑的操作方式：LEFT_CLICK / RIGHT_CLICK / SNEAK_LEFT_CLICK / SNEAK_RIGHT_CLICK / NONE")
            @Default("NONE")
            BindTrigger unbindTrigger,

            @Comment("是否允许对已绑定链接箱重新指向其他父箱（需配合 bind-trigger 或 unbind-trigger 使用）")
            @Default("true")
            boolean allowRebind
    ) {
        public static final LinkedChestSettings DEFAULT = new LinkedChestSettings(
                LinkedChestBreakAction.INVALIDATE, true, true, true, 0, 0, true, true, BoundItemTemplate.DEFAULT,
                BindTrigger.LEFT_CLICK, BindTrigger.NONE, true
        );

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
            @Comment("放置特殊箱子时播放的音效")
            @Default("none") SoundSpec chestPlace,
            @Comment("破坏特殊箱子时播放的音效")
            @Default("none") SoundSpec chestBreak,
            @Comment("链接箱成功绑定父箱时播放的音效")
            @Default("entity.experience_orb.pickup;PLAYER;0.8;1.2") SoundSpec linkBind,
            @Comment("链接箱解除绑定时播放的音效")
            @Default("block.lever.click;PLAYER;0.8;0.8") SoundSpec linkUnbind,
            @Comment("向存储单元存入物品时播放的音效")
            @Default("none") SoundSpec storageDeposit,
            @Comment("从存储单元取出物品时播放的音效")
            @Default("none") SoundSpec storageWithdraw,
            @Comment("向已绑定物品的存储单元放入其他物品被拒绝时的提示音效")
            @Default("entity.villager.no;PLAYER;0.7;1.0") SoundSpec storageWrongItem,
            @Comment("存储单元已满无法继续存入时的提示音效")
            @Default("block.note_block.bass;PLAYER;0.7;0.8") SoundSpec storageFull,
            @Comment("多页箱子翻页时的提示音效")
            @Default("ui.button.click;PLAYER;0.6;1.2") SoundSpec pageTurn,
            @Comment("自动售卖箱成功售出物品时播放的音效")
            @Default("none") SoundSpec autoSell,
            @Comment("打开特殊箱子界面时播放的音效")
            @Default("none") SoundSpec chestOpen,
            @Comment("关闭特殊箱子界面时播放的音效")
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
