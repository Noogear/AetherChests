package com.aetherchests.config;

import com.aetherchests.api.chest.ChestType;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.configlib.CodecRegistry;
import com.aetherchests.configlib.ConfigDiagnostics;
import com.aetherchests.configlib.ConfigSection;
import com.aetherchests.configlib.YamlConfigLoader;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMaps;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Loads and holds AetherChests core settings, prices.yml, and chests/*.yml profiles via {@code aether-config}.
 */
public final class PluginConfig {

    private static final List<String> DEFAULT_CHEST_FILES = List.of(
            "storage_units.yml",
            "collectors.yml",
            "sell_chests.yml",
            "linked_chests.yml"
    );

    private static final Set<String> CORE_ROOT_KEYS = Set.of(
            "database", "settings", "craftengine", "storage-unit-gui", "linked-chest", "hologram"
    );
    private static final Set<String> DATABASE_KEYS = Set.of(
            "type", "host", "port", "database", "username", "password", "prefix",
            "use-ssl", "allow-public-key-retrieval", "max-pool-size",
            "auto-save-interval-ticks", "delete-invalid-world"
    );
    private static final Set<String> SETTINGS_KEYS = Set.of(
            "maximum-pickup-delay", "max-stacks-on-drop", "explode-drop-chance",
            "compact-number-format", "suction-interval-ticks", "sell-interval-ticks",
            "particle-interval-ticks", "sell-command", "sell-notify-interval-ticks",
            "stacker-provider", "detailed-sell-notifier", "allow-adjacent-special-chests"
    );
    private static final Set<String> CRAFTENGINE_KEYS = Set.of("enabled");
    private static final Set<String> GUI_ROOT_KEYS = Set.of("empty-display-item", "filled-display-item");

    private final Path dataDirectory;
    private final Function<String, @Nullable InputStream> resourceOpener;
    private final Function<String, Component> titleRenderer;
    private final ChestProfileParser.ItemTemplateFactory itemFactory;
    private final Logger logger;

    private DatabaseConfig databaseConfig;
    private int maximumPickupDelay = 32767;
    private int maxStacksOnDrop = -1;
    private int explodeDropChance = 100;
    private boolean compactNumberFormat = true;
    private int suctionIntervalTicks = 10;
    private int sellIntervalTicks = 20;
    private int particleIntervalTicks = 5;
    private String sellCommand = "";
    private long sellNotifyIntervalTicks = 12000L;
    private StackerProviderType stackerProviderType = StackerProviderType.AUTO;
    private boolean detailedSellNotifier = true;
    private boolean allowAdjacentSpecialChests = true;
    private boolean craftEngineEnabled = true;

    private StorageUnitGuiConfig storageUnitGuiConfig = StorageUnitGuiConfig.DEFAULT;
    private LinkedChestConfig linkedChestConfig = LinkedChestConfig.DEFAULT;
    private HologramConfig hologramConfig = HologramConfig.DEFAULT;
    private volatile Reference2DoubleMap<Material> defaultPrices = Reference2DoubleMaps.emptyMap();
    private volatile Reference2ObjectMap<Material, BigDecimal> defaultUnitPrices = Reference2ObjectMaps.emptyMap();
    private final Map<String, ChestProfile> profiles = new ConcurrentHashMap<>();
    private final Map<String, ChestProfile> profilesByCraftEngineBlock = new ConcurrentHashMap<>();

    public PluginConfig(JavaPlugin plugin, MessageService messageService) {
        this(
                plugin.getDataFolder().toPath(),
                plugin::getResource,
                messageService::deserialize,
                ChestProfileParser.bukkitItemFactory(messageService),
                plugin.getLogger()
        );
    }

    public PluginConfig(
            Path dataDirectory,
            Function<String, @Nullable InputStream> resourceOpener,
            Function<String, Component> titleRenderer,
            ChestProfileParser.ItemTemplateFactory itemFactory,
            Logger logger
    ) {
        this.dataDirectory = dataDirectory;
        this.resourceOpener = resourceOpener;
        this.titleRenderer = titleRenderer;
        this.itemFactory = itemFactory;
        this.logger = logger;
        reload();
    }

    public void reload() {
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        CodecRegistry codecs = AetherCodecs.createRegistry();

        ConfigSection root = YamlConfigLoader.loadFile(
                dataDirectory.resolve("config.yml"),
                () -> resourceOpener.apply("config.yml"),
                diagnostics,
                codecs
        );
        root.warnUnknownKeys(CORE_ROOT_KEYS);

        loadDatabaseSettings(root.section("database"));
        loadGeneralSettings(root.section("settings"));
        craftEngineEnabled = readCraftEngineEnabled(root);
        storageUnitGuiConfig = loadStorageGuiConfig(root.section("storage-unit-gui"));
        linkedChestConfig = loadLinkedChestConfig(root.section("linked-chest"));
        hologramConfig = loadHologramConfig(root.section("hologram"));

        ConfigSection pricesRoot = YamlConfigLoader.loadFile(
                dataDirectory.resolve("prices.yml"),
                () -> resourceOpener.apply("prices.yml"),
                diagnostics,
                codecs
        );
        pricesRoot.warnUnknownKeys(Set.of("prices"));
        loadPrices(pricesRoot.section("prices"));

        Map<String, Supplier<@Nullable InputStream>> defaultChestResources = new LinkedHashMap<>();
        for (String name : DEFAULT_CHEST_FILES) {
            defaultChestResources.put(name, () -> resourceOpener.apply("chests/" + name));
        }
        Map<String, ConfigSection> chestFiles = YamlConfigLoader.loadDirectory(
                dataDirectory.resolve("chests"),
                defaultChestResources,
                diagnostics,
                codecs
        );

        Map<String, ChestProfile> loadedProfiles = new LinkedHashMap<>();
        for (Map.Entry<String, ConfigSection> fileEntry : chestFiles.entrySet()) {
            ConfigSection fileSection = fileEntry.getValue();
            fileSection.warnUnknownKeys(Set.of("chests"));
            ConfigSection chestsSection = fileSection.section("chests");
            for (String chestId : chestsSection.keys()) {
                String normalizedId = chestId.toLowerCase(Locale.ROOT);
                if (loadedProfiles.containsKey(normalizedId)) {
                    diagnostics.error(
                            fileEntry.getKey(),
                            chestsSection.fullPath(chestId),
                            "Duplicate chest profile id '" + chestId + "', skipping duplicate definition."
                    );
                    continue;
                }
                ConfigSection profileSection = chestsSection.section(chestId);
                ChestProfileParser.parse(chestId, profileSection, titleRenderer, itemFactory)
                        .ifPresent(profile -> loadedProfiles.put(normalizedId, profile));
            }
        }

        profiles.clear();
        profilesByCraftEngineBlock.clear();
        profiles.putAll(loadedProfiles);
        for (ChestProfile profile : loadedProfiles.values()) {
            if (profile.chestType() == ChestType.LINKED_CHEST) {
                continue;
            }
            String blockId = profile.carrier().craftEngineBlockId();
            if (blockId != null && !blockId.isBlank()) {
                profilesByCraftEngineBlock.put(blockId.toLowerCase(Locale.ROOT), profile);
            }
        }

        diagnostics.flush(logger);
        logger.info("Loaded " + profiles.size() + " chest profiles from " + chestFiles.size() + " file(s).");
    }

    private void loadDatabaseSettings(ConfigSection db) {
        db.warnUnknownKeys(DATABASE_KEYS);
        databaseConfig = new DatabaseConfig(
                db.getEnum("type", DatabaseType.class, DatabaseType.SQLITE),
                nonNull(db.getString("host", "localhost"), "localhost"),
                db.getInt("port", 3306, 1, 65535),
                nonNull(db.getString("database", "aetherchests"), "aetherchests"),
                nonNull(db.getString("username", "root"), "root"),
                nonNull(db.getString("password", "password"), "password"),
                nonNull(db.getString("prefix", "aether_"), "aether_"),
                db.getBoolean("use-ssl", false),
                db.getBoolean("allow-public-key-retrieval", true),
                db.getInt("max-pool-size", 8, 1, 64),
                db.getLong("auto-save-interval-ticks", 1200L, 0L, Long.MAX_VALUE),
                db.getBoolean("delete-invalid-world", false)
        );
    }

    private void loadGeneralSettings(ConfigSection settings) {
        settings.warnUnknownKeys(SETTINGS_KEYS);
        maximumPickupDelay = settings.getInt("maximum-pickup-delay", 32767, 0, 32767);
        maxStacksOnDrop = settings.getInt("max-stacks-on-drop", -1, -1, Integer.MAX_VALUE);
        explodeDropChance = settings.getInt("explode-drop-chance", 100, 0, 100);
        compactNumberFormat = settings.getBoolean("compact-number-format", true);
        suctionIntervalTicks = settings.getInt("suction-interval-ticks", 10, 1, 72000);
        sellIntervalTicks = settings.getInt("sell-interval-ticks", 20, 1, 72000);
        particleIntervalTicks = settings.getInt("particle-interval-ticks", 5, 1, 72000);
        sellCommand = nonNull(settings.getString("sell-command", ""), "");
        sellNotifyIntervalTicks = settings.getLong("sell-notify-interval-ticks", 12000L, 0L, Long.MAX_VALUE);
        stackerProviderType = parseStackerProviderType(settings);
        detailedSellNotifier = settings.getBoolean("detailed-sell-notifier", true);
        allowAdjacentSpecialChests = settings.getBoolean("allow-adjacent-special-chests", true);
    }

    private static StackerProviderType parseStackerProviderType(ConfigSection settings) {
        String raw = settings.getString("stacker-provider", "AUTO");
        if (raw == null || raw.isBlank()) {
            return StackerProviderType.AUTO;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "AUTO" -> StackerProviderType.AUTO;
            case "ROSESTACKER" -> StackerProviderType.ROSESTACKER;
            case "DEFAULT", "VANILLA", "NONE" -> StackerProviderType.DEFAULT;
            default -> {
                settings.diagnostics().warn(
                        settings.source(),
                        settings.fullPath("stacker-provider"),
                        "Unknown stacker-provider '" + raw + "' (expected AUTO, ROSESTACKER, or DEFAULT); defaulting to AUTO."
                );
                yield StackerProviderType.AUTO;
            }
        };
    }

    private StorageUnitGuiConfig loadStorageGuiConfig(ConfigSection gui) {
        if (gui.isEmpty()) {
            return StorageUnitGuiConfig.DEFAULT;
        }
        gui.warnUnknownKeys(GUI_ROOT_KEYS);

        ConfigSection empty = gui.section("empty-display-item");
        empty.warnUnknownKeys(Set.of("material", "name", "lore"));
        Material emptyMaterial = empty.has("material")
                ? empty.decode("material", Material.class, Material.BLACK_STAINED_GLASS_PANE)
                : Material.BLACK_STAINED_GLASS_PANE;
        if (emptyMaterial == null || (Bukkit.getServer() != null && !emptyMaterial.isItem())) {
            emptyMaterial = Material.BLACK_STAINED_GLASS_PANE;
        }
        String emptyName = nonNull(empty.getString("name", "<gray>空存储单元"), "<gray>空存储单元");
        List<String> emptyLore = empty.getStringList("lore");

        ConfigSection filled = gui.section("filled-display-item");
        filled.warnUnknownKeys(Set.of("name", "lore"));
        String filledName = nonNull(filled.getString("name", "<aqua>{item_name} <dark_gray>| <gold>存储单元"), "<aqua>{item_name} <dark_gray>| <gold>存储单元");
        List<String> filledLore = filled.getStringList("lore");

        return new StorageUnitGuiConfig(emptyMaterial, emptyName, emptyLore, filledName, filledLore);
    }

    private LinkedChestConfig loadLinkedChestConfig(ConfigSection linked) {
        if (linked.isEmpty()) {
            return LinkedChestConfig.DEFAULT;
        }
        linked.warnUnknownKeys(Set.of(
                "on-parent-break",
                "bound-item-name",
                "bound-item-lore",
                "owner-only-bind",
                "require-parent-container-permission",
                "owner-only-place"
        ));
        LinkedChestBreakAction action = linked.getEnum(
                "on-parent-break",
                LinkedChestBreakAction.class,
                LinkedChestBreakAction.INVALIDATE
        );
        String boundName = nonNull(
                linked.getString("bound-item-name", LinkedChestConfig.DEFAULT.boundItemName()),
                LinkedChestConfig.DEFAULT.boundItemName()
        );
        List<String> boundLore = linked.has("bound-item-lore")
                ? linked.getStringList("bound-item-lore")
                : LinkedChestConfig.DEFAULT.boundItemLore();
        boolean ownerOnlyBind = linked.getBoolean("owner-only-bind", true);
        boolean requireParentContainerPermission = linked.getBoolean("require-parent-container-permission", true);
        boolean ownerOnlyPlace = linked.getBoolean("owner-only-place", true);
        return new LinkedChestConfig(
                action,
                boundName,
                boundLore,
                ownerOnlyBind,
                requireParentContainerPermission,
                ownerOnlyPlace
        );
    }

    private HologramConfig loadHologramConfig(ConfigSection holo) {
        if (holo.isEmpty()) {
            return HologramConfig.DEFAULT;
        }
        holo.warnUnknownKeys(Set.of(
                "enabled",
                "view-distance",
                "scan-interval-ticks",
                "default-refresh-interval-ticks",
                "sales-window-seconds"
        ));
        boolean enabled = holo.getBoolean("enabled", true);
        double viewDistance = holo.getDouble("view-distance", 24.0, 2.0, 128.0);
        int scanIntervalTicks = holo.getInt("scan-interval-ticks", 10, 1, 1200);
        long defaultRefreshTicks = holo.getLong("default-refresh-interval-ticks", 20L, 0L, 72000L);
        int salesWindowSeconds = holo.getInt("sales-window-seconds", 600, 10, 86400);

        return HologramConfig.of(
                enabled,
                viewDistance,
                scanIntervalTicks,
                defaultRefreshTicks,
                salesWindowSeconds
        );
    }

    private void loadPrices(ConfigSection prices) {
        if (prices.isEmpty()) {
            this.defaultPrices = Reference2DoubleMaps.emptyMap();
            this.defaultUnitPrices = Reference2ObjectMaps.emptyMap();
            return;
        }
        Reference2DoubleOpenHashMap<Material> doubleMap = new Reference2DoubleOpenHashMap<>();
        doubleMap.defaultReturnValue(-1.0);
        Reference2ObjectOpenHashMap<Material, BigDecimal> decimalMap = new Reference2ObjectOpenHashMap<>();
        for (String key : prices.keys()) {
            Material material = Material.matchMaterial(key);
            if (material == null) {
                prices.diagnostics().warn(prices.source(), prices.fullPath(key), "Unknown material '" + key + "' in prices.yml.");
                continue;
            }
            double price = prices.getDouble(key, -1.0, 0.0, Double.MAX_VALUE);
            if (price > 0.0) {
                doubleMap.put(material, price);
                decimalMap.put(material, BigDecimal.valueOf(price));
            }
        }
        if (doubleMap.isEmpty()) {
            this.defaultPrices = Reference2DoubleMaps.emptyMap();
            this.defaultUnitPrices = Reference2ObjectMaps.emptyMap();
            return;
        }
        doubleMap.trim();
        decimalMap.trim();
        this.defaultPrices = Reference2DoubleMaps.unmodifiable(doubleMap);
        this.defaultUnitPrices = Reference2ObjectMaps.unmodifiable(decimalMap);
    }

    public static boolean isCraftEngineEnabled(JavaPlugin plugin) {
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        ConfigSection root = YamlConfigLoader.loadFile(
                plugin.getDataFolder().toPath().resolve("config.yml"),
                () -> plugin.getResource("config.yml"),
                diagnostics,
                AetherCodecs.createRegistry()
        );
        diagnostics.flush(plugin.getLogger());
        return readCraftEngineEnabled(root);
    }

    public static boolean readCraftEngineEnabled(ConfigSection root) {
        if (root == null) {
            return true;
        }
        ConfigSection ce = root.section("craftengine");
        ce.warnUnknownKeys(CRAFTENGINE_KEYS);
        return ce.getBoolean("enabled", true);
    }

    private static String nonNull(@Nullable String value, String fallback) {
        return value != null ? value : fallback;
    }

    public DatabaseConfig getDatabaseConfig() {
        return databaseConfig;
    }

    public int getMaximumPickupDelay() {
        return maximumPickupDelay;
    }

    public int getMaxStacksOnDrop() {
        return maxStacksOnDrop;
    }

    public int getExplodeDropChance() {
        return explodeDropChance;
    }

    public boolean isCompactNumberFormat() {
        return compactNumberFormat;
    }

    public int getSuctionIntervalTicks() {
        return suctionIntervalTicks;
    }

    public int getSellIntervalTicks() {
        return sellIntervalTicks;
    }

    public int getParticleIntervalTicks() {
        return particleIntervalTicks;
    }

    public String getSellCommand() {
        return sellCommand;
    }

    public long getSellNotifyIntervalTicks() {
        return sellNotifyIntervalTicks;
    }

    public StackerProviderType getStackerProviderType() {
        return stackerProviderType;
    }

    public boolean isDetailedSellNotifier() {
        return detailedSellNotifier;
    }

    public boolean isAllowAdjacentSpecialChests() {
        return allowAdjacentSpecialChests;
    }

    public boolean isCraftEngineEnabled() {
        return craftEngineEnabled;
    }

    public StorageUnitGuiConfig getStorageUnitGuiConfig() {
        return storageUnitGuiConfig;
    }

    public LinkedChestConfig getLinkedChestConfig() {
        return linkedChestConfig;
    }

    public HologramConfig getHologramConfig() {
        return hologramConfig;
    }

    public Map<Material, Double> getDefaultPrices() {
        return defaultPrices;
    }

    public @Nullable BigDecimal getDefaultUnitPrice(@Nullable Material material) {
        return material == null ? null : defaultUnitPrices.get(material);
    }

    public @Nullable ChestProfile getProfile(String id) {
        return id == null ? null : profiles.get(id.toLowerCase(Locale.ROOT));
    }

    public @Nullable ChestProfile getProfileByCraftEngineBlock(String blockId) {
        return blockId == null ? null : profilesByCraftEngineBlock.get(blockId.toLowerCase(Locale.ROOT));
    }

    public Collection<ChestProfile> getAllProfiles() {
        return Collections.unmodifiableCollection(profiles.values());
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

    public record DatabaseConfig(
            DatabaseType type,
            String host,
            int port,
            String database,
            String username,
            String password,
            String prefix,
            boolean useSsl,
            boolean allowPublicKeyRetrieval,
            int maxPoolSize,
            long autoSaveIntervalTicks,
            boolean deleteInvalidWorld
    ) {
    }

    public enum LinkedChestBreakAction {
        INVALIDATE,
        DESTROY
    }

    public record LinkedChestConfig(
            LinkedChestBreakAction onParentBreak,
            String boundItemName,
            List<String> boundItemLore,
            boolean ownerOnlyBind,
            boolean requireParentContainerPermission,
            boolean ownerOnlyPlace
    ) {
        public LinkedChestConfig(
                LinkedChestBreakAction onParentBreak,
                String boundItemName,
                List<String> boundItemLore
        ) {
            this(onParentBreak, boundItemName, boundItemLore, true, true, true);
        }

        public static final LinkedChestConfig DEFAULT = new LinkedChestConfig(
                LinkedChestBreakAction.INVALIDATE,
                "<gradient:#a855f7:#ec4899><bold>链接箱</bold></gradient> <dark_gray>(<green>已绑定</green>)",
                List.of(
                        "<gray>父箱类型: <white>{parent_name}",
                        "<gray>父箱主人: <aqua>{owner}",
                        "<gray>父箱坐标: <yellow>{world} <gray>({x}, {y}, {z})",
                        "<gray>放置后将完全共享父箱的外观、功能与存储"
                ),
                true,
                true,
                true
        );
    }

    public record StorageUnitGuiConfig(
            Material emptyMaterial,
            String emptyName,
            List<String> emptyLore,
            String filledName,
            List<String> filledLore
    ) {
        public static final StorageUnitGuiConfig DEFAULT = new StorageUnitGuiConfig(
                Material.BLACK_STAINED_GLASS_PANE,
                "<gray>空存储单元",
                List.of("<gray>请投入物品"),
                "<aqua>{item_name} <dark_gray>| <gold>存储单元",
                List.of("<gray>数量: <gold>{amount_exact}")
        );
    }

    public record HologramConfig(
            boolean enabled,
            double viewDistance,
            double viewDistanceSq,
            int chunkRadius,
            int scanIntervalTicks,
            long defaultRefreshIntervalTicks,
            int salesWindowSeconds,
            long salesWindowMillis
    ) {
        public static final HologramConfig DEFAULT = of(
                true,
                24.0,
                10,
                20L,
                600
        );

        public static HologramConfig of(
                boolean enabled,
                double viewDistance,
                int scanIntervalTicks,
                long defaultRefreshIntervalTicks,
                int salesWindowSeconds
        ) {
            double clampedDist = Math.max(2.0, viewDistance);
            int radius = Math.max(1, (int) Math.ceil(clampedDist / 16.0));
            return new HologramConfig(
                    enabled,
                    clampedDist,
                    clampedDist * clampedDist,
                    radius,
                    Math.max(1, scanIntervalTicks),
                    Math.max(0L, defaultRefreshIntervalTicks),
                    Math.max(10, salesWindowSeconds),
                    Math.max(10, salesWindowSeconds) * 1000L
            );
        }
    }
}
