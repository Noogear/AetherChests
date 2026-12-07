package com.aether.chests.config;

import com.aether.config.paper.MessageBundle;

import com.aether.database.DatabaseConfig;

import com.aether.config.core.AetherDataLayout;

import com.aether.config.bind.SyncMode;
import com.aether.config.bind.UnknownKeyPolicy;
import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.DirectoryConfig;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.interpolate.InterpolationMode;
import com.aether.config.node.SourceSpan;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.command.argument.Suggest;
import com.aether.common.format.NumberFormatConfig;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.format.NumberFormatter;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Coordinates AetherChests configuration lifecycle ({@code config.yml}, {@code prices.yml}, and
 * {@code chests/*.yml}) via {@code aether-config}'s {@link ConfigManager}, {@link ConfigHandle},
 * and {@link DirectoryConfig}.
 */
public final class PluginConfig {

    private static final String[] DEFAULT_CHEST_RESOURCES = {
            "chests/storage-units.yml",
            "chests/collectors.yml",
            "chests/sell-chests.yml",
            "chests/linked-chests.yml"
    };

    public record ReloadReport(
            boolean success,
            boolean changed,
            ConfigDiagnostics diagnostics,
            int profileCount
    ) {
    }

    private record ProfileIndex(
            Map<String, ChestProfile> byId,
            Map<String, ChestProfile> byCraftEngineBlock,
            List<Suggest.Item> profileSuggestions
    ) {
        static final ProfileIndex EMPTY = new ProfileIndex(Map.of(), Map.of(), List.of());
    }

    private final ConfigManager configManager;
    private final ConfigHandle<MainConfig> mainHandle;
    private final ConfigHandle<PricesConfig> pricesHandle;
    private final DirectoryConfig<ChestProfile> chestsDirectory;
    private final Consumer<ConfigDiagnostics> diagnosticConsumer;
    private final Consumer<String> infoSink;

    private volatile ConfigDiagnostics lastDiagnostics;
    private volatile ProfileIndex profileIndex = ProfileIndex.EMPTY;
    private volatile NumberFormatter numberFormatter;

    public PluginConfig(
            ConfigManager configManager,
            AetherChestsPlugin plugin,
            MessageBundle messageService
    ) {
        this(
                configManager,
                plugin.getDataFolder().toPath(),
                PaperDiagnostics.resourceProvider(plugin),
                messageService::deserialize,
                ChestProfileParser.bukkitItemFactory(messageService),
                diag -> PaperDiagnostics.flush(diag, plugin.getComponentLogger()),
                plugin.getComponentLogger()::info
        );
    }

    public PluginConfig(
            ConfigManager configManager,
            Path dataDirectory,
            ResourceProvider resourceProvider,
            Function<String, Component> titleRenderer,
            ChestProfileParser.ItemTemplateFactory itemFactory,
            Consumer<ConfigDiagnostics> diagnosticConsumer,
            Consumer<String> infoSink
    ) {
        this.configManager = Objects.requireNonNull(configManager, "configManager");
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(resourceProvider, "resourceProvider");
        Objects.requireNonNull(titleRenderer, "titleRenderer");
        Objects.requireNonNull(itemFactory, "itemFactory");
        this.diagnosticConsumer = Objects.requireNonNull(diagnosticConsumer, "diagnosticConsumer");
        this.infoSink = Objects.requireNonNull(infoSink, "infoSink");

        this.mainHandle = configManager.load(
                MainConfig.class,
                dataDirectory.resolve("config.yml"),
                resourceProvider,
                "config.yml"
        );
        AetherDataLayout layout = AetherDataLayout.of(dataDirectory);
        this.pricesHandle = configManager.load(
                PricesConfig.class,
                layout.settingFile("prices"),
                resourceProvider,
                layout.settingResource("prices")
        );
        this.chestsDirectory = configManager.directory(dataDirectory.resolve("chests"))
                .<ChestProfile>factory((id, section) ->
                        ChestProfileParser.parse(id, section, titleRenderer, itemFactory).orElse(null))
                .rootKey("chests")
                .supportInheritance()
                .recursive()
                .duplicatePolicy(DirectoryConfig.DuplicateKeyPolicy.ERROR_AND_SKIP)
                .defaults(resourceProvider, DirectoryConfig.DefaultSeedPolicy.ONLY_WHEN_EMPTY, DEFAULT_CHEST_RESOURCES)
                .load();

        ConfigDiagnostics startup = new ConfigDiagnostics();
        startup.addAll(mainHandle.lastDiagnostics());
        startup.addAll(pricesHandle.lastDiagnostics());
        startup.addAll(chestsDirectory.diagnostics());

        this.profileIndex = buildProfileIndex(chestsDirectory.all(), startup);
        this.numberFormatter = NumberFormatter.of(mainHandle.get().numberFormat());
        this.lastDiagnostics = startup;
        diagnosticConsumer.accept(startup);
        infoSink.accept("Loaded " + profileIndex.byId().size() + " chest profile(s) via aether-config.");
    }

    public static ConfigManager createConfigManager() {
        return ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(AetherCodecs::registerDefaults)
                .syncMode(SyncMode.PATCH_MISSING)
                .unknownKeys(UnknownKeyPolicy.ERROR)
                .strictMode(true)
                .interpolation(InterpolationMode.ENV_AND_SYS)
                .build();
    }

    public static boolean isCraftEngineEnabled(AetherChestsPlugin plugin) {
        return isCraftEngineEnabled(
                plugin.getDataFolder().toPath(),
                PaperDiagnostics.resourceProvider(plugin),
                diag -> PaperDiagnostics.flush(diag, plugin.getComponentLogger())
        );
    }

    public static boolean isCraftEngineEnabled(
            Path dataDirectory,
            ResourceProvider resourceProvider,
            Consumer<ConfigDiagnostics> diagnosticConsumer
    ) {
        ConfigManager bootstrapManager = ConfigManager.builder()
                .format(YamlFormat.create())
                .syncMode(SyncMode.CREATE_IF_MISSING)
                .unknownKeys(UnknownKeyPolicy.IGNORE)
                .build();
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        ConfigSection root = bootstrapManager.loadSection(
                dataDirectory.resolve("config.yml"),
                resourceProvider,
                "config.yml",
                diagnostics
        );
        diagnosticConsumer.accept(diagnostics);
        return readCraftEngineEnabled(root);
    }

    public static boolean readCraftEngineEnabled(@Nullable ConfigSection root) {
        if (root == null) {
            return true;
        }
        return root.section("craftengine").getBoolean("enabled", true);
    }

    public ReloadReport reload() {
        ReloadResult<MainConfig> mainRes = mainHandle.reload();
        ReloadResult<PricesConfig> pricesRes = pricesHandle.reload();
        ReloadResult<Map<String, ChestProfile>> chestsRes = chestsDirectory.reload();

        ConfigDiagnostics combined = new ConfigDiagnostics();
        combined.addAll(mainRes.diagnostics());
        combined.addAll(pricesRes.diagnostics());
        combined.addAll(chestsRes.diagnostics());

        if (mainRes.changed()) {
            this.numberFormatter = NumberFormatter.of(mainHandle.get().numberFormat());
        }
        if (chestsRes.changed()) {
            this.profileIndex = buildProfileIndex(chestsRes.value(), combined);
        }

        this.lastDiagnostics = combined;
        diagnosticConsumer.accept(combined);

        int count = profileIndex.byId().size();
        if (chestsRes.changed()) {
            infoSink.accept("Reloaded " + count + " chest profile(s) via aether-config.");
        }
        return new ReloadReport(
                mainRes.success() && pricesRes.success() && chestsRes.success(),
                mainRes.changed() || pricesRes.changed() || chestsRes.changed(),
                combined,
                count
        );
    }

    private static ProfileIndex buildProfileIndex(Map<String, ChestProfile> rawEntries, ConfigDiagnostics diagnostics) {
        if (rawEntries.isEmpty()) {
            return ProfileIndex.EMPTY;
        }
        Map<String, ChestProfile> byId = new LinkedHashMap<>(rawEntries.size());
        Map<String, ChestProfile> byCeBlock = new LinkedHashMap<>();

        for (Map.Entry<String, ChestProfile> entry : rawEntries.entrySet()) {
            ChestProfile profile = entry.getValue();
            if (profile == null) {
                continue;
            }
            String normalizedId = profile.id().toLowerCase(Locale.ROOT);
            if (byId.containsKey(normalizedId)) {
                diagnostics.error(
                        DiagnosticCategory.SCHEMA,
                        SourceSpan.ofSource("chests"),
                        "chests." + profile.id(),
                        "Duplicate chest profile id '" + profile.id() + "' (case-insensitive collision); skipping."
                );
                continue;
            }
            byId.put(normalizedId, profile);
            if (profile.chestType() != ChestType.LINKED_CHEST) {
                String blockId = profile.carrier().craftEngineBlockId();
                if (blockId != null && !blockId.isBlank()) {
                    byCeBlock.put(blockId.toLowerCase(Locale.ROOT), profile);
                }
            }
        }
        return new ProfileIndex(
                Collections.unmodifiableMap(byId),
                Collections.unmodifiableMap(byCeBlock),
                byId.values().stream().map(profile -> Suggest.item(profile.id(), profile.displayName())).toList()
        );
    }

    public ConfigManager configManager() {
        return configManager;
    }

    public ConfigHandle<MainConfig> mainHandle() {
        return mainHandle;
    }

    public ConfigHandle<PricesConfig> pricesHandle() {
        return pricesHandle;
    }

    public DirectoryConfig<ChestProfile> chestsDirectory() {
        return chestsDirectory;
    }

    public MainConfig main() {
        return mainHandle.get();
    }

    public MainConfig.CommandSettings commands() {
        return mainHandle.get().commands();
    }

    public DatabaseConfig database() {
        return mainHandle.get().database();
    }

    public MainConfig.GeneralSettings settings() {
        return mainHandle.get().settings();
    }

    public MainConfig.PlacementLimitSettings limits() {
        return mainHandle.get().limits();
    }

    public MainConfig.HooksSettings hooks() {
        return mainHandle.get().hooks();
    }

    public com.aether.protection.ProtectionConfig protection() {
        return mainHandle.get().protection();
    }

    public MainConfig.CraftEngineSettings craftEngine() {
        return mainHandle.get().craftengine();
    }

    public MainConfig.HologramSettings hologram() {
        return mainHandle.get().hologram();
    }


    public MainConfig.LinkedChestSettings linkedChest() {
        return mainHandle.get().linkedChest();
    }

    public MainConfig.SoundSettings sounds() {
        return mainHandle.get().sounds();
    }

    public NumberFormatter numberFormatter() {
        return numberFormatter;
    }

    public String formatCompactAmount(BigInteger value) {
        NumberFormatConfig nf = mainHandle.get().numberFormat();
        boolean custom = !nf.equals(MainConfig.DEFAULT_NUMBER_FORMAT);
        if (!custom && !settings().compactNumberFormat()) {
            return NumberFormatUtil.formatExact(value);
        }
        NumberFormatter formatter = this.numberFormatter;
        return formatter != null ? formatter.format(value) : NumberFormatUtil.formatCompact(value);
    }

    public String formatCurrency(BigDecimal value) {
        if (value == null) {
            return "0";
        }
        NumberFormatConfig nf = mainHandle.get().numberFormat();
        boolean custom = !nf.equals(MainConfig.DEFAULT_NUMBER_FORMAT);
        NumberFormatter formatter = this.numberFormatter;
        if (formatter != null && (custom || settings().compactNumberFormat())) {
            return formatter.formatCurrency(value);
        }
        return NumberFormatUtil.formatMoney(value, settings().compactNumberFormat());
    }

    public PricesConfig prices() {
        return pricesHandle.get();
    }

    public Map<Material, Double> defaultPrices() {
        return pricesHandle.get().defaultPrices();
    }

    public @Nullable BigDecimal defaultUnitPrice(@Nullable Material material) {
        return pricesHandle.get().unitPrice(material);
    }

    public @Nullable BigDecimal defaultUnitPrice(@Nullable ItemStack itemStack) {
        return pricesHandle.get().unitPrice(itemStack);
    }

    public @Nullable ChestProfile profile(@Nullable String id) {
        return id == null ? null : profileIndex.byId().get(id.toLowerCase(Locale.ROOT));
    }

    public @Nullable ChestProfile profileByCraftEngineBlock(@Nullable String blockId) {
        return blockId == null ? null : profileIndex.byCraftEngineBlock().get(blockId.toLowerCase(Locale.ROOT));
    }

    public Collection<ChestProfile> allProfiles() {
        return profileIndex.byId().values();
    }

    public List<Suggest.Item> profileSuggestions() {
        return profileIndex.profileSuggestions();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return lastDiagnostics;
    }
}
