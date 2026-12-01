package com.aether.chests;

import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.sell.PriceProvider;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.chests.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.hook.ChestCarrierBridge;
import com.aether.chests.hook.protection.ProtectionService;
import com.aether.chests.platform.NmsPlatformLoader;
import com.aether.chests.platform.SuctionBounds;
import com.aether.chests.service.SuctionService;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.chests.util.BlockPosKey;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.chests.util.ItemUtil;
import com.aether.common.format.NumberFormatUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AetherChestsUnitTest {

    @Test
    void numberFormattingSupportsArbitraryBigIntegers() {
        assertEquals("999", NumberFormatUtil.formatCompact(BigInteger.valueOf(999)));
        assertEquals("1K", NumberFormatUtil.formatCompact(BigInteger.valueOf(1_000)));
        assertEquals("12.34K", NumberFormatUtil.formatCompact(BigInteger.valueOf(12_345)));
        assertEquals("1.5M", NumberFormatUtil.formatCompact(BigInteger.valueOf(1_500_000)));
        assertEquals("1,234,567", NumberFormatUtil.formatExact(BigInteger.valueOf(1_234_567)));
        assertEquals("1Oc", NumberFormatUtil.formatCompact(new BigInteger("1000000000000000000000000000")));
    }

    @Test
    void blockPosKeySerializesAndMapsToChunkKey() {
        BlockPosKey pos = new BlockPosKey("world_nether", -17, 64, 33);
        BlockPosKey restored = BlockPosKey.deserialize(pos.serialize());
        assertEquals(pos, restored);
        assertEquals(new ChunkKey("world_nether", -2, 2), restored.toChunkKey());
        assertThrows(IllegalArgumentException.class, () -> BlockPosKey.deserialize("invalid"));
    }

    @Test
    void noopCarrierBridgeRemainsSafeWithoutCraftEngine() {
        ChestCarrierBridge bridge = ChestCarrierBridge.NOOP;
        assertFalse(bridge.isAvailable());
        assertTrue(bridge.isReadyForValidation());
        assertFalse(bridge.isCustomChestBlock(null));
        assertNull(bridge.createCustomItem(null, 1));
    }

    @Test
    void emptyMatcherDoesNotMatchItemsAndChestTypesExist() {
        assertTrue(ItemMatcher.EMPTY.isEmpty());
        assertFalse(ItemMatcher.EMPTY.matches((ItemStack) null));
        assertFalse(ItemMatcher.EMPTY.matches((Material) null));
        assertEquals(3, ChestType.values().length);
    }

    @Test
    void craftEngineConfigToggleDefaultsTrueAndRespectsFalse() {
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        ConfigManager manager = PluginConfig.createConfigManager();

        ConfigSection empty = manager.parseSection("config.yml", new StringReader(""), diagnostics);
        assertTrue(PluginConfig.readCraftEngineEnabled(empty));

        ConfigSection disabled = manager.parseSection(
                "config.yml",
                new StringReader("craftengine:\n  enabled: false\n"),
                diagnostics
        );
        assertFalse(PluginConfig.readCraftEngineEnabled(disabled));

        ConfigSection enabled = manager.parseSection(
                "config.yml",
                new StringReader("craftengine:\n  enabled: true\n"),
                diagnostics
        );
        assertTrue(PluginConfig.readCraftEngineEnabled(enabled));
        assertFalse(diagnostics.hasErrors());
    }

    @Test
    void modularChestDirectoryLoaderSupportsSingleFileMultipleChests(@TempDir Path dataDir) throws Exception {
        Files.writeString(dataDir.resolve("config.yml"), """
                database:
                  type: SQLITE
                  prefix: test_
                  auto-save-interval-ticks: 600
                settings:
                  compact-number-format: false
                  suction-interval-ticks: 10
                craftengine:
                  enabled: false
                """, StandardCharsets.UTF_8);

        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), """
                prices:
                  DIAMOND: 200.0
                  STONE: 2.5
                """, StandardCharsets.UTF_8);

        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir.resolve("nested"));
        Files.writeString(chestsDir.resolve("bundle.yml"), """
                chests:
                  barrel_unit:
                    type: STORAGE_UNIT
                    carrier:
                      item:
                        material: 'craftengine:pack:barrel_wand'
                      block:
                        material: 'CraftEngine:pack:barrel_unit'
                    storage:
                      max-amount: '100000'
                    interaction:
                      has-signal: false
                      allow-output: false
                    visuals:
                      title: '<aqua>Barrel'
                  scalar_suction:
                    type: CHEST
                    storage:
                      rows: 6
                      pages: 2
                    suction:
                      enabled: true
                      range: 7
                      blacklist:
                        - BEDROCK
                    visuals:
                      particles:
                        idle:
                          - type: FLAME
                            count: 3
                            offset: 0.5
                """, StandardCharsets.UTF_8);

        Files.writeString(chestsDir.resolve("nested/collector.yml"), """
                chests:
                  rect_collector:
                    type: CHEST
                    suction:
                      enabled: true
                      chunk: false
                      range:
                        x: 8
                        y: 2
                        z: 4
                    sell:
                      enabled: true
                      multiplier: 1.5
                      deposit-method: BANK
                """, StandardCharsets.UTF_8);

        PluginConfig cfg = loadTestConfig(dataDir);
        assertFalse(cfg.craftEngine().enabled());
        assertFalse(cfg.settings().compactNumberFormat());
        assertEquals(10, cfg.settings().suctionIntervalTicks());
        assertEquals(200.0, cfg.defaultPrices().get(Material.DIAMOND));
        assertEquals(3, cfg.allProfiles().size());

        ChestProfile barrel = cfg.profile("barrel_unit");
        assertNotNull(barrel);
        assertEquals(ChestType.STORAGE_UNIT, barrel.chestType());
        assertEquals(Material.CHEST, barrel.carrier().itemMaterial());
        assertEquals("pack:barrel_wand", barrel.carrier().craftEngineItemId());
        assertEquals(Material.CHEST, barrel.carrier().blockMaterial());
        assertEquals("pack:barrel_unit", barrel.carrier().craftEngineBlockId());
        assertEquals(new BigInteger("100000"), barrel.storage().maxAmount());
        assertFalse(barrel.interaction().hasSignal());
        assertFalse(barrel.interaction().allowOutput());
        assertEquals(barrel, cfg.profileByCraftEngineBlock("pack:barrel_unit"));

        ChestProfile scalar = cfg.profile("scalar_suction");
        assertNotNull(scalar);
        assertEquals(54, scalar.storage().defaultSize());
        assertEquals(2, scalar.storage().defaultPages());
        assertEquals(7, scalar.suction().rangeX());
        assertEquals(7, scalar.suction().rangeY());
        assertEquals(7, scalar.suction().rangeZ());
        assertEquals(1, scalar.visuals().idleParticles().size());
        assertEquals(Particle.FLAME, scalar.visuals().idleParticles().get(0).particle());

        ChestProfile rect = cfg.profile("rect_collector");
        assertNotNull(rect);
        assertEquals(8, rect.suction().rangeX());
        assertEquals(2, rect.suction().rangeY());
        assertEquals(4, rect.suction().rangeZ());
        assertTrue(rect.sell().enabled());
        assertEquals(1.5, rect.sell().multiplier());
        assertEquals("BANK", rect.sell().depositMethod());
    }

    @Test
    void containerAndDoubleChestMaterialRulesAreConsistent() {
        assertTrue(ItemUtil.isContainerMaterial(Material.CHEST));
        assertTrue(ItemUtil.isContainerMaterial(Material.TRAPPED_CHEST));
        assertTrue(ItemUtil.isContainerMaterial(Material.BARREL));
        assertFalse(ItemUtil.isContainerMaterial(Material.ENDER_CHEST));
        assertFalse(ItemUtil.isContainerMaterial(Material.SHULKER_BOX));
        assertFalse(ItemUtil.isContainerMaterial(Material.STONE));

        assertTrue(ItemUtil.isDoubleChestMaterial(Material.CHEST));
        assertTrue(ItemUtil.isDoubleChestMaterial(Material.TRAPPED_CHEST));
        assertFalse(ItemUtil.isDoubleChestMaterial(Material.BARREL));
    }

    @Test
    void unloadedChestSnapshotRoundTripAndSaleQuoteDefaults() {
        java.util.UUID placer = java.util.UUID.randomUUID();
        BlockPosKey pos = new BlockPosKey("world", 10, 64, -20);
        ChestSnapshot snapshot = new ChestSnapshot(
                pos,
                placer.toString(),
                null,
                "storage_unit",
                ChestType.STORAGE_UNIT,
                new byte[0],
                new byte[0],
                "12345678901234567890",
                "-1",
                null,
                LinkState.ACTIVE
        );
        UnloadedChestData data = UnloadedChestData.fromSnapshot(snapshot, null);
        assertEquals(pos, data.position());
        assertEquals(placer, data.placer());
        assertEquals(new BigInteger("12345678901234567890"), data.storageAmount());
        assertEquals(BigInteger.valueOf(-1), data.storageMaxAmount());

        PriceProvider provider = (owner, stack) -> java.util.Optional.of(java.math.BigDecimal.TEN);
        PriceProvider.SaleQuote customQuote = new PriceProvider.SaleQuote(java.math.BigDecimal.valueOf(25), 5);
        assertEquals(java.math.BigDecimal.valueOf(25), customQuote.totalPrice());
        assertEquals(5, customQuote.consumedAmount());
        assertTrue(provider.getSellPrice(null, null).isPresent());
    }

    @Test
    void suctionBoundsSupportScalarZeroThreeAxisAndChunkModes() {
        BlockPosKey pos = new BlockPosKey("world", 10, 64, -20);

        ChestProfile disabled = createSuctionProfile(false, false, 5, 5, 5);
        assertNull(AbstractAetherChest.computeSuctionBounds(pos, disabled));

        ChestProfile zeroRange = createSuctionProfile(true, false, 0, 0, 0);
        assertEquals(
                new SuctionBounds(false, 10, 64, -20, 11, 65, -19),
                AbstractAetherChest.computeSuctionBounds(pos, zeroRange)
        );

        ChestProfile uniform = createSuctionProfile(true, false, 5, 5, 5);
        assertEquals(
                new SuctionBounds(false, 5, 59, -25, 16, 70, -14),
                AbstractAetherChest.computeSuctionBounds(pos, uniform)
        );

        ChestProfile asymmetric = createSuctionProfile(true, false, 8, 2, 4);
        assertEquals(
                new SuctionBounds(false, 2, 62, -24, 19, 67, -15),
                AbstractAetherChest.computeSuctionBounds(pos, asymmetric)
        );

        BlockPosKey negChunkPos = new BlockPosKey("world_nether", -17, 64, 33);
        ChestProfile chunkProfile = createSuctionProfile(true, true, 0, 64, 0);
        SuctionBounds negChunkBounds = AbstractAetherChest.computeSuctionBounds(negChunkPos, chunkProfile);
        assertEquals(new SuctionBounds(true, -32, 0, 32, -16, 129, 48), negChunkBounds);
        assertTrue(negChunkBounds.contains(-32.0, 0.0, 32.0));
        assertFalse(negChunkBounds.contains(-16.0, 0.0, 32.0));
        assertFalse(negChunkBounds.contains(-32.0, 0.0, 48.0));
    }

    @Test
    void platformLoaderRoutesMinecraftVersionsAcrossEras() {
        assertEquals(List.of("v1_21_4"), NmsPlatformLoader.resolveGenerationCandidates("1.21.4"));
        assertEquals(List.of("v1_21_4"), NmsPlatformLoader.resolveGenerationCandidates("1.21.5"));
        assertEquals(List.of("v1_21_6", "v1_21_4"), NmsPlatformLoader.resolveGenerationCandidates("1.21.6"));
        assertEquals(List.of("v1_21_6", "v1_21_4"), NmsPlatformLoader.resolveGenerationCandidates("1.21.8"));
        assertEquals(List.of("v1_21_9", "v1_21_6"), NmsPlatformLoader.resolveGenerationCandidates("1.21.9"));
        assertEquals(List.of("v1_21_9", "v1_21_6"), NmsPlatformLoader.resolveGenerationCandidates("1.21.11"));
        assertEquals(List.of("v26_1"), NmsPlatformLoader.resolveGenerationCandidates("26.1.2"));
        assertEquals(List.of("v26_1"), NmsPlatformLoader.resolveGenerationCandidates("26.2"));
        assertEquals(List.of("v26_3"), NmsPlatformLoader.resolveGenerationCandidates("26.3"));
        assertEquals(List.of("v26_3"), NmsPlatformLoader.resolveGenerationCandidates("26.4"));
    }

    @Test
    void schemeAStaggeredPhaseOffsetsAndGuardsWorkWithoutServer() {
        assertEquals(0L, AbstractAetherChest.computeChunkPhaseOffset(null));

        Set<Long> chunkPhases = new HashSet<>();
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) {
                long phase = AbstractAetherChest.computeChunkPhaseOffset(new ChunkKey("world", cx, cz));
                assertTrue(phase >= 0L && phase < 240L);
                chunkPhases.add(phase);
            }
        }
        assertTrue(chunkPhases.size() > 1);

        Set<Long> blockPhases = new HashSet<>();
        blockPhases.add(AbstractAetherChest.computeBlockPhaseOffset(10, 64, -20));
        blockPhases.add(AbstractAetherChest.computeBlockPhaseOffset(11, 64, -20));
        blockPhases.add(AbstractAetherChest.computeBlockPhaseOffset(10, 65, -20));
        blockPhases.add(AbstractAetherChest.computeBlockPhaseOffset(10, 64, -19));
        for (long phase : blockPhases) {
            assertTrue(phase >= 0L && phase < 240L);
        }
        assertEquals(4, blockPhases.size());

        SuctionService service = new SuctionService(null);
        assertFalse(service.collectChunkItems(null, List.of(), null));
        assertFalse(service.collectNearbyItems(null, null, createSuctionProfile(true, false, 5, 5, 5)));
    }

    @Test
    void abstractChestBackoffIntervalRespectsBaseAndCap() {
        assertEquals(10L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 0));
        assertEquals(10L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 5));
        assertEquals(20L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 6));
        assertEquals(20L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 11));
        assertEquals(30L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 12));
        assertEquals(30L, AbstractAetherChest.computeEffectiveSuctionInterval(10L, 100));

        assertEquals(40L, AbstractAetherChest.computeEffectiveSuctionInterval(20L, 6));
        assertEquals(40L, AbstractAetherChest.computeEffectiveSuctionInterval(20L, 12));
        assertEquals(60L, AbstractAetherChest.computeEffectiveSuctionInterval(60L, 12));
    }

    @Test
    void itemMatcherAndTitlePlaceholdersExcludeLegacyFormats() {
        ItemMatcher matcher = ItemMatcher.compile(List.of("DIAMOND", "COBBLESTONE", " ", ""));
        assertFalse(matcher.isEmpty());
        assertTrue(matcher.matches(Material.DIAMOND));
        assertTrue(matcher.matches(Material.COBBLESTONE));
        assertFalse(matcher.matches(Material.DIRT));
        assertFalse(matcher.matches(Material.AIR));
        assertFalse(matcher.matches((Material) null));

        // Legacy "MATERIAL:DATA" syntax and legacy "{0}" placeholder are intentionally not supported.
        assertTrue(ItemMatcher.compile(List.of("COBBLESTONE:0")).isEmpty());
        assertFalse(StorageUnitChest.hasDynamicPlaceholdersForTitle("<gray>{0}"));
        assertTrue(StorageUnitChest.hasDynamicPlaceholdersForTitle("<gray>{amount_formatted}"));

        ItemMatcher wildcard = ItemMatcher.compile(List.of("*"));
        assertFalse(wildcard.isEmpty());
        assertTrue(wildcard.matches(Material.DIAMOND));
        assertFalse(wildcard.matches(Material.AIR));
    }

    @Test
    void pluginConfigUsesTenTickDefaultSuctionIntervalAndImmutableFastutilPrices(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("settings")); Files.writeString(tempDir.resolve("settings/prices.yml"), """
                prices:
                  DIAMOND: 250.5
                """, StandardCharsets.UTF_8);

        PluginConfig cfg = loadTestConfig(
                tempDir,
                path -> path.equals("config.yml")
                        ? new java.io.ByteArrayInputStream("settings:\n  explode-drop-chance: 50\n".getBytes(StandardCharsets.UTF_8))
                        : null,
                null
        );
        assertEquals(10, cfg.settings().suctionIntervalTicks());
        assertEquals(50, cfg.settings().explodeDropChance());
        assertEquals(250.5, cfg.defaultPrices().get(Material.DIAMOND));
        assertEquals(0, new java.math.BigDecimal("250.5").compareTo(cfg.defaultUnitPrice(Material.DIAMOND)));
        assertNull(cfg.defaultUnitPrice(Material.DIRT));
        assertThrows(UnsupportedOperationException.class, () -> cfg.defaultPrices().put(Material.STONE, 1.0));
        assertEquals(MainConfig.LinkedChestBreakAction.INVALIDATE, cfg.linkedChest().onParentBreak());
    }

    @Test
    void linkedChestConfigSnapshotAndStateTransitionsWorkSafely(@TempDir Path dataDir) throws Exception {
        Files.writeString(dataDir.resolve("config.yml"), """
                linked-chest:
                  on-parent-break: DESTROY
                  bound-item:
                    name: "<light_purple>Linked"
                    lore:
                      - "<gray>{world}:{x},{y},{z}"
                    glow: true
                """, StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("linked.yml"), """
                chests:
                  linked_chest:
                    type: LINKED_CHEST
                    visuals:
                      title: '<light_purple>链接箱'
                """, StandardCharsets.UTF_8);

        PluginConfig cfg = loadTestConfig(dataDir);
        assertEquals(MainConfig.LinkedChestBreakAction.DESTROY, cfg.linkedChest().onParentBreak());
        assertEquals("<light_purple>Linked", cfg.linkedChest().boundItem().name());
        ChestProfile linkedProfile = cfg.profile("linked_chest");
        assertNotNull(linkedProfile);
        assertEquals(ChestType.LINKED_CHEST, linkedProfile.chestType());

        BlockPosKey childPos = new BlockPosKey("world", 100, 70, 200);
        BlockPosKey parentPos = new BlockPosKey("world", -10, 64, -20);
        java.util.UUID placer = java.util.UUID.randomUUID();

        ChestSnapshot activeSnap = new ChestSnapshot(
                childPos,
                placer.toString(),
                null,
                "linked_chest",
                ChestType.LINKED_CHEST,
                new byte[0],
                new byte[0],
                "0",
                "-1",
                parentPos,
                LinkState.ACTIVE
        );
        UnloadedChestData activeData = UnloadedChestData.fromSnapshot(activeSnap, linkedProfile);
        assertEquals(parentPos, activeData.linkedParent());
        assertEquals(LinkState.ACTIVE, activeData.linkState());

        UnloadedChestData invalidatedData = activeData.withLinkState(LinkState.INVALIDATED);
        assertNull(invalidatedData.linkedParent());
        assertEquals(LinkState.INVALIDATED, invalidatedData.linkState());

        LinkedAetherChest linked = new LinkedAetherChest(null, placer, null, childPos, linkedProfile);
        linked.loadFromUnloaded(invalidatedData);
        assertTrue(linked.isLinkedInvalidated());
        assertFalse(linked.needsTicking());
        assertEquals(0, linked.computeRedstoneSignal());
        assertEquals(0, linked.getTotalSlotCount());
        assertTrue(linked.isNativeEmpty());
        assertSameOrEquals(linked, linked.resolveBackingChest());
        assertEquals(LinkState.INVALIDATED, linked.createSnapshot().linkState());
    }

    @Test
    void linkedChestSupportsSeparatedCarrierAndAppearanceParticleOverrides(@TempDir Path dataDir) throws Exception {
        Files.writeString(dataDir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("variants.yml"), """
                chests:
                  parent_barrel:
                    type: CHEST
                    carrier:
                      item:
                        material: BARREL
                      block:
                        material: 'craftengine:pack:shared_barrel'
                    visuals:
                      particles:
                        idle:
                          - type: FLAME
                            count: 2
                            offset: 0.3
                  inherit_link:
                    type: LINKED_CHEST
                    carrier:
                      item:
                        material: AMETHYST_SHARD
                  override_link:
                    type: LINKED_CHEST
                    carrier:
                      item:
                        material: ENDER_EYE
                        inherit-parent: true
                      block:
                        material: 'craftengine:pack:shared_barrel'
                    visuals:
                      particles:
                        idle:
                          - type: PORTAL
                            count: 4
                            offset: 0.5
                  silent_link:
                    type: LINKED_CHEST
                    carrier:
                      block:
                        override-parent: false
                        material: CHEST
                    visuals:
                      particles:
                        override-parent: true
                        idle: []
                        open: []
                """, StandardCharsets.UTF_8);

        PluginConfig cfg = loadTestConfig(dataDir);

        ChestProfile parent = cfg.profile("parent_barrel");
        ChestProfile inheritLink = cfg.profile("inherit_link");
        ChestProfile overrideLink = cfg.profile("override_link");
        ChestProfile silentLink = cfg.profile("silent_link");
        assertNotNull(parent);
        assertNotNull(inheritLink);
        assertNotNull(overrideLink);
        assertNotNull(silentLink);

        // Regular profile retains CraftEngine block ownership over LINKED_CHEST overrides.
        assertEquals(parent, cfg.profileByCraftEngineBlock("pack:shared_barrel"));

        assertEquals(Material.AMETHYST_SHARD, inheritLink.carrier().itemMaterial());
        assertFalse(inheritLink.carrier().inheritParentItem());
        assertFalse(inheritLink.carrier().overrideParentBlock());
        assertFalse(inheritLink.visuals().overrideParentParticles());

        assertEquals(Material.ENDER_EYE, overrideLink.carrier().itemMaterial());
        assertTrue(overrideLink.carrier().inheritParentItem());
        assertTrue(overrideLink.carrier().overrideParentBlock());
        assertEquals(Material.CHEST, overrideLink.carrier().blockMaterial());
        assertEquals("pack:shared_barrel", overrideLink.carrier().craftEngineBlockId());
        assertTrue(overrideLink.visuals().overrideParentParticles());
        assertEquals(1, overrideLink.visuals().idleParticles().size());
        assertEquals(Particle.PORTAL, overrideLink.visuals().idleParticles().get(0).particle());

        assertFalse(silentLink.carrier().overrideParentBlock());
        assertTrue(silentLink.visuals().overrideParentParticles());
        assertTrue(silentLink.visuals().idleParticles().isEmpty());
        assertTrue(silentLink.visuals().openParticles().isEmpty());

        BlockPosKey childPos = new BlockPosKey("world", 12, 65, -8);
        LinkedAetherChest overrideNode = new LinkedAetherChest(null, java.util.UUID.randomUUID(), null, childPos, overrideLink);
        assertEquals(overrideLink, overrideNode.getVisualParticleProfile());
    }

    @Test
    void bundledDefaultConfigsLoadAllTemplatesCleanly(@TempDir Path tempDir) {
        List<String> logged = new java.util.ArrayList<>();
        PluginConfig cfg = loadTestConfig(
                tempDir,
                res -> AetherChestsUnitTest.class.getClassLoader().getResourceAsStream(res),
                logged
        );

        assertNotNull(cfg.profile("storage_unit"));
        assertNotNull(cfg.profile("suction_storage"));
        assertNotNull(cfg.profile("chunk_collector"));
        assertNotNull(cfg.profile("sell_chest"));
        assertNotNull(cfg.profile("linked_chest"));
        assertEquals(5, cfg.allProfiles().size());
        assertTrue(cfg.settings().allowAdjacentSpecialChests());
        assertTrue(cfg.hologram().enabled());
        assertEquals(24.0, cfg.hologram().viewDistance());
        assertEquals(600, cfg.hologram().salesWindowSeconds());
        var unitHolo = cfg.profile("storage_unit").visuals().hologram();
        assertTrue(unitHolo.iconEnabled());
        assertTrue(unitHolo.storageUnitPlaceholders());
        assertEquals(1.72, unitHolo.offsetY());
        assertEquals(1.32, unitHolo.iconOffsetY());
        assertEquals(0.85f, unitHolo.textScale());
        assertEquals(0.45f, unitHolo.iconScale());
        assertTrue(cfg.profile("sell_chest").visuals().titleMiniMessage().contains("{owner}"));
        assertTrue(cfg.profile("storage_unit").visuals().titleMiniMessage().contains("{item_name}"));
        assertTrue(cfg.profile("storage_unit").visuals().titleMiniMessage().contains("{amount_formatted}"));
        assertTrue(cfg.profile("suction_storage").visuals().titleMiniMessage().contains("{item_name}"));
        assertTrue(cfg.profile("suction_storage").visuals().titleMiniMessage().contains("{amount_formatted}"));
        assertTrue(cfg.profile("sell_chest").visuals().hologram().salesPlaceholders());
        assertFalse(cfg.profile("sell_chest").visuals().hologram().iconEnabled());
        assertTrue(cfg.profile("chunk_collector").visuals().hologram().isPureStaticRuntime());
        assertFalse(cfg.profile("linked_chest").visuals().hologram().overrideParent());
        assertTrue(logged.stream().noneMatch(msg -> msg.startsWith("WARNING:") || msg.startsWith("SEVERE:")),
                () -> "Unexpected warnings/errors loading default configs: " + logged);
    }

    @Test
    void messageServiceResolvesBraceAndAnglePlaceholdersSafely() {
        MessageBundle service = MessageBundle.inMemory(java.util.Map.of(), "<dark_gray>[<aqua>AetherChests</aqua>] ");
        service.setPrefix("<dark_gray>[<aqua>AetherChests</aqua>] ");

        Component msg = service.deserialize(
                "<prefix><green>已给予 <white>{player}</white> x<yellow>{amount}</yellow> <white>{name}</white> {unknown}",
                Placeholder.unparsed("player", "Steve<red>X"),
                Placeholder.unparsed("amount", "16"),
                Placeholder.component("name", Component.text("无限存储单元"))
        );
        String plain = PlainTextComponentSerializer.plainText().serialize(msg);
        assertEquals("[AetherChests] 已给予 Steve<red>X x16 无限存储单元 {unknown}", plain);

        Component angleAndBracePrefix = service.deserialize(
                "{prefix}<gray>({page}/{pages}) <white><parent_name>",
                Placeholder.unparsed("page", "2"),
                Placeholder.unparsed("pages", "5"),
                Placeholder.component("parent_name", service.deserialize("<gradient:#38bdf8:#818cf8>总库</gradient>"))
        );
        assertEquals(
                "[AetherChests] (2/5) 总库",
                PlainTextComponentSerializer.plainText().serialize(angleAndBracePrefix)
        );

        Component sellLine = service.deserialize(
                "<gray>- <white><lang:{item}></white> <gray>x<yellow>{amount}</yellow> → <green>+{price}</green>",
                Placeholder.component("item", Component.translatable("item.minecraft.diamond")),
                Placeholder.unparsed("amount", "64"),
                Placeholder.unparsed("price", "3.2K")
        );
        String sellPlain = PlainTextComponentSerializer.plainText().serialize(sellLine);
        assertFalse(sellPlain.contains("{item}"));
        assertTrue(sellPlain.contains("x64"));
        assertTrue(sellPlain.contains("+3.2K"));
    }

    @Test
    void inlineCraftEngineMaterialSyntaxParsesCleanlyAndRejectsLegacyKeys(@TempDir Path dataDir) throws Exception {
        Files.writeString(dataDir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("ce_syntax.yml"), """
                chests:
                  ce_inline:
                    type: STORAGE_UNIT
                    carrier:
                      item:
                        material: 'CraftEngine:my_pack:custom_item'
                      block:
                        material: 'craftengine:my_pack:custom_block'
                  ce_empty:
                    type: CHEST
                    carrier:
                      item:
                        material: 'craftengine:   '
                      block:
                        material: 'craftengine:'
                  ce_legacy:
                    type: CHEST
                    carrier:
                      item:
                        craftengine-item: 'legacy:item'
                      block:
                        craftengine-block: 'legacy:block'
                """, StandardCharsets.UTF_8);

        List<String> logged = new java.util.ArrayList<>();
        PluginConfig cfg = loadTestConfig(dataDir, n -> null, logged);

        ChestProfile inline = cfg.profile("ce_inline");
        assertNotNull(inline);
        assertEquals("my_pack:custom_item", inline.carrier().craftEngineItemId());
        assertEquals("my_pack:custom_block", inline.carrier().craftEngineBlockId());
        assertEquals(Material.CHEST, inline.carrier().itemMaterial());
        assertEquals(Material.CHEST, inline.carrier().blockMaterial());
        assertEquals(inline, cfg.profileByCraftEngineBlock("my_pack:custom_block"));

        ChestProfile empty = cfg.profile("ce_empty");
        assertNotNull(empty);
        assertNull(empty.carrier().craftEngineItemId());
        assertNull(empty.carrier().craftEngineBlockId());

        assertTrue(logged.stream().anyMatch(msg -> msg.contains("Empty CraftEngine item id")));
        assertTrue(logged.stream().anyMatch(msg -> msg.contains("Empty CraftEngine block id")));
        assertTrue(logged.stream().anyMatch(msg -> msg.contains("craftengine-item")));
        assertTrue(logged.stream().anyMatch(msg -> msg.contains("craftengine-block")));
    }

    @Test
    void stackerProviderSettingParsesVariantsAndDefaultsSafely(@TempDir Path dataDir) throws Exception {
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("empty.yml"), "chests: {}", StandardCharsets.UTF_8);

        List<String> logged = new java.util.ArrayList<>();

        // 1. Omitted -> AUTO
        Files.writeString(dataDir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        PluginConfig cfgAuto = loadTestConfig(dataDir, n -> null, logged);
        assertEquals(MainConfig.StackerProviderType.AUTO, cfgAuto.settings().stackerProvider());

        // 2. ROSESTACKER
        Files.writeString(dataDir.resolve("config.yml"), """
                settings:
                  stacker-provider: ROSESTACKER
                """, StandardCharsets.UTF_8);
        PluginConfig cfgRose = loadTestConfig(dataDir, n -> null, logged);
        assertEquals(MainConfig.StackerProviderType.ROSESTACKER, cfgRose.settings().stackerProvider());

        // 3. DEFAULT
        Files.writeString(dataDir.resolve("config.yml"), """
                settings:
                  stacker-provider: DEFAULT
                """, StandardCharsets.UTF_8);
        PluginConfig cfgDefault = loadTestConfig(dataDir, n -> null, logged);
        assertEquals(MainConfig.StackerProviderType.DEFAULT, cfgDefault.settings().stackerProvider());

        // 4. Unknown / legacy values -> warn and default to AUTO
        logged.clear();
        Files.writeString(dataDir.resolve("config.yml"), """
                settings:
                  stacker-provider: UNKNOWN_STACKER
                """, StandardCharsets.UTF_8);
        PluginConfig cfgUnknown = loadTestConfig(dataDir, n -> null, logged);
        assertEquals(MainConfig.StackerProviderType.AUTO, cfgUnknown.settings().stackerProvider());
        assertTrue(logged.stream().anyMatch(msg -> msg.startsWith("WARNING:") && msg.contains("stacker-provider")));
    }

    @Test
    void suctionBoundsVerticalSpanAndBandMergePreventHollowUnions() {
        SuctionBounds compact = new SuctionBounds(false, 0, 60, 0, 16, 72, 16);
        assertTrue(compact.isNormalSpan(48.0, 64.0));

        SuctionBounds wideHorizontal = new SuctionBounds(false, -30, 60, -30, 30, 72, 30);
        assertFalse(wideHorizontal.isNormalSpan(48.0, 64.0));

        SuctionBounds tallVertical = new SuctionBounds(false, 0, -64, 0, 16, 65, 16);
        assertFalse(tallVertical.isNormalSpan(48.0, 64.0));

        // Same floor / nearby elevation merges cleanly.
        SuctionBounds sameFloor = new SuctionBounds(false, 2, 64, 2, 12, 76, 12);
        assertTrue(SuctionBounds.canMergeVertically(compact.minY(), compact.maxY(), sameFloor, 64.0, 24.0));

        // Vertical gap > 24 blocks splits into a separate band so unrelated middle sections are skipped.
        SuctionBounds deepBasement = new SuctionBounds(false, 0, -60, 0, 16, -48, 16);
        SuctionBounds surfaceFarm = new SuctionBounds(false, 0, -10, 0, 16, 2, 16);
        assertFalse(SuctionBounds.canMergeVertically(deepBasement.minY(), deepBasement.maxY(), surfaceFarm, 64.0, 24.0));

        // Merged vertical span > 64 blocks also forces a split even when gap <= 24.
        SuctionBounds lower = new SuctionBounds(false, 0, 0, 0, 16, 40, 16);
        SuctionBounds upper = new SuctionBounds(false, 0, 50, 0, 16, 70, 16);
        assertFalse(SuctionBounds.canMergeVertically(lower.minY(), lower.maxY(), upper, 64.0, 24.0));
    }

    @Test
    void itemMatcherExposesFiniteMaterialSetsForInvertedIndexing() {
        assertFalse(ItemMatcher.EMPTY.hasFiniteMaterialSet());
        assertNull(ItemMatcher.EMPTY.resolveFiniteMaterials());

        ItemMatcher wildcard = ItemMatcher.compile(List.of("*"));
        assertFalse(wildcard.hasFiniteMaterialSet());
        assertNull(wildcard.resolveFiniteMaterials());

        ItemMatcher sorterFilter = ItemMatcher.compile(List.of("DIAMOND", "EMERALD", "GOLD_INGOT"));
        assertTrue(sorterFilter.hasFiniteMaterialSet());
        assertEquals(
                Set.of(Material.DIAMOND, Material.EMERALD, Material.GOLD_INGOT),
                sorterFilter.resolveFiniteMaterials()
        );
    }

    @Test
    void chunkCornersCenterAndNearestChestPriorityWorkDeterministically() {
        ChestProfile chunkStorage = createSuctionProfile(true, true, 5, 64, 5);
        BlockPosKey swCornerPos = new BlockPosKey("world", 0, 64, 0);
        BlockPosKey neCornerPos = new BlockPosKey("world", 15, 64, 15);
        SuctionBounds swBounds = AbstractAetherChest.computeSuctionBounds(swCornerPos, chunkStorage);
        SuctionBounds neBounds = AbstractAetherChest.computeSuctionBounds(neCornerPos, chunkStorage);
        assertNotNull(swBounds);
        assertEquals(neBounds, swBounds);
        assertTrue(swBounds.isNormalSpan(48.0, 192.0));

        // All four corners and center of chunk (0, 0) are covered; x=16 / z=16 boundary belongs to adjacent chunks.
        assertTrue(swBounds.contains(0.01, 64.0, 0.01));
        assertTrue(swBounds.contains(15.99, 64.0, 0.01));
        assertTrue(swBounds.contains(0.01, 64.0, 15.99));
        assertTrue(swBounds.contains(15.99, 64.0, 15.99));
        assertTrue(swBounds.contains(8.0, 64.0, 8.0));
        assertFalse(swBounds.contains(16.0, 64.0, 8.0));
        assertFalse(swBounds.contains(8.0, 64.0, 16.0));

        // Near (15, 64, 15), NE corner chest wins strictly over SW corner chest; near (0, 64, 0), SW wins.
        double dSwAtNe = SuctionBounds.distanceSquaredToBlockCenter(15.2, 64.0, 15.2, 0.5, 64.5, 0.5);
        double dNeAtNe = SuctionBounds.distanceSquaredToBlockCenter(15.2, 64.0, 15.2, 15.5, 64.5, 15.5);
        assertTrue(SuctionBounds.hasNearestPrecedence(dNeAtNe, 15.5, 64.5, 15.5, dSwAtNe, 0.5, 64.5, 0.5));

        double dSwAtSw = SuctionBounds.distanceSquaredToBlockCenter(0.8, 64.0, 0.8, 0.5, 64.5, 0.5);
        double dNeAtSw = SuctionBounds.distanceSquaredToBlockCenter(0.8, 64.0, 0.8, 15.5, 64.5, 15.5);
        assertTrue(SuctionBounds.hasNearestPrecedence(dSwAtSw, 0.5, 64.5, 0.5, dNeAtSw, 15.5, 64.5, 15.5));

        // Exact equidistant midpoint breaks ties deterministically by block center coordinates (lower Y/X/Z first).
        double midSw = SuctionBounds.distanceSquaredToBlockCenter(8.0, 64.5, 8.0, 0.5, 64.5, 0.5);
        double midNe = SuctionBounds.distanceSquaredToBlockCenter(8.0, 64.5, 8.0, 15.5, 64.5, 15.5);
        assertEquals(midSw, midNe);
        assertTrue(SuctionBounds.hasNearestPrecedence(midSw, 0.5, 64.5, 0.5, midNe, 15.5, 64.5, 15.5));
        assertFalse(SuctionBounds.hasNearestPrecedence(midNe, 15.5, 64.5, 15.5, midSw, 0.5, 64.5, 0.5));
    }

    @Test
    void dirtyIdempotencyAndNeedsTickingHonorParticlesAndSuctionWithoutServer() {
        ChestProfile silentNoSuction = createSuctionProfile(false, false, 0, 0, 0);
        ChestProfile suctionNoParticles = createSuctionProfile(true, true, 5, 64, 5);
        BlockPosKey pos = new BlockPosKey("world", 3, 64, 9);

        LinkedAetherChest linked = new LinkedAetherChest(null, java.util.UUID.randomUUID(), null, pos, silentNoSuction);
        assertFalse(linked.isDirty());
        linked.markDirty();
        linked.markDirty();
        assertTrue(linked.isDirty());
        assertTrue(linked.consumeDirty());
        assertFalse(linked.isDirty());
        assertFalse(linked.needsTicking());

        LinkedAetherChest customLike = new LinkedAetherChest(null, java.util.UUID.randomUUID(), null, pos, suctionNoParticles);
        customLike.setCustomCarrier(true);
        assertTrue(customLike.isCustomCarrier());
        assertTrue(customLike.needsTicking());

        com.aether.chests.platform.ChunkTickerHandle handle = new com.aether.chests.platform.ChunkTickerHandle() {
            @Override
            public void markRemoved() {
            }

            @Override
            public boolean isRemoved() {
                return false;
            }
        };
        handle.onChunkTopologyChanged();
    }

    @Test
    void ownerNamePersistsInSnapshotsAndResolvesFallbackWithoutServer() {
        java.util.UUID ownerId = java.util.UUID.randomUUID();
        java.util.UUID otherId = java.util.UUID.randomUUID();
        BlockPosKey pos = new BlockPosKey("world", 42, 64, -18);

        ChestSnapshot snap = new ChestSnapshot(
                pos,
                ownerId.toString(),
                "Steve",
                "linked_chest",
                ChestType.LINKED_CHEST,
                new byte[0],
                new byte[0],
                "0",
                "-1",
                new BlockPosKey("world", 0, 64, 0),
                LinkState.ACTIVE
        );
        UnloadedChestData data = UnloadedChestData.fromSnapshot(snap, null);
        assertEquals("Steve", data.placerName());
        assertEquals("Steve", data.withLinkState(LinkState.INVALIDATED).placerName());

        ChestProfile linkedProfile = createSuctionProfile(false, false, 0, 0, 0);
        LinkedAetherChest chest = new LinkedAetherChest(null, ownerId, "Alex", pos, linkedProfile);
        assertEquals("Alex", chest.getPlacerName());
        assertEquals("Alex", chest.getOwnerName());
        assertTrue(chest.isOwnedBy(ownerId));
        assertFalse(chest.isOwnedBy(otherId));
        assertFalse(chest.isOwnedBy(AbstractAetherChest.UNKNOWN_PLACER));

        chest.setPlacer(otherId, "Bob");
        assertEquals(otherId, chest.getPlacer());
        assertEquals("Bob", chest.getOwnerName());
        assertTrue(chest.isOwnedBy(otherId));

        LinkedAetherChest unknownChest = new LinkedAetherChest(null, AbstractAetherChest.UNKNOWN_PLACER, null, pos, linkedProfile);
        assertNull(unknownChest.getPlacerName());
        assertEquals(AbstractAetherChest.UNKNOWN_OWNER_NAME, unknownChest.resolveOwnerDisplayName());

        MessageBundle msgService = MessageBundle.inMemory(java.util.Map.of(), "<dark_gray>[<aqua>AetherChests</aqua>] ");
        Component loreLine = msgService.deserialize(
                "<gray>父箱主人: <aqua>{owner} <gray>/ <white>{placer}",
                Placeholder.unparsed("owner", "Steve<red>X"),
                Placeholder.unparsed("placer", "Alex")
        );
        assertEquals("父箱主人: Steve<red>X / Alex", PlainTextComponentSerializer.plainText().serialize(loreLine));

        assertFalse(AbstractAetherChest.hasOwnerPlaceholders("<gradient:#38bdf8:#818cf8>无限存储单元</gradient>"));
        assertTrue(AbstractAetherChest.hasOwnerPlaceholders("<aqua>{owner}</aqua>"));
        assertTrue(AbstractAetherChest.hasOwnerPlaceholders("<aqua><parent_owner></aqua>"));
        assertTrue(AbstractAetherChest.hasOwnerPlaceholders("<aqua>{placer}</aqua>"));
    }

    @Test
    void linkedChestPermissionSettingsParseDefaultsAndOverrides(@TempDir Path dataDir) throws Exception {
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("empty.yml"), "chests: {}", StandardCharsets.UTF_8);

        Files.writeString(dataDir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        PluginConfig defaults = loadTestConfig(dataDir);
        assertTrue(defaults.linkedChest().ownerOnlyBind());
        assertTrue(defaults.linkedChest().requireParentContainerPermission());
        assertTrue(defaults.linkedChest().ownerOnlyPlace());

        List<String> logged = new java.util.ArrayList<>();
        Files.writeString(dataDir.resolve("config.yml"), """
                linked-chest:
                  owner-only-bind: false
                  require-parent-container-permission: false
                  owner-only-place: false
                """, StandardCharsets.UTF_8);
        PluginConfig overridden = loadTestConfig(dataDir, n -> null, logged);
        assertFalse(overridden.linkedChest().ownerOnlyBind());
        assertFalse(overridden.linkedChest().requireParentContainerPermission());
        assertFalse(overridden.linkedChest().ownerOnlyPlace());
        assertTrue(logged.stream().noneMatch(msg -> msg.startsWith("WARNING:") || msg.startsWith("SEVERE:")),
                () -> "Unexpected warnings parsing linked-chest permissions: " + logged);
    }

    @Test
    void preMonitorProtectionProbeSkipsMonitorOwningPluginAndCraftEngine() {
        org.bukkit.plugin.Plugin selfPlugin = fakePlugin("AetherChests", true);
        org.bukkit.plugin.Plugin craftEnginePlugin = fakePlugin("CraftEngine", true);
        org.bukkit.plugin.Plugin territoryPlugin = fakePlugin("Residence", true);
        org.bukkit.plugin.Plugin loggerPlugin = fakePlugin("CoreProtect", true);

        org.bukkit.event.Listener dummyListener = new org.bukkit.event.Listener() {};
        AtomicBoolean selfCalled = new AtomicBoolean(false);
        AtomicBoolean craftEngineCalled = new AtomicBoolean(false);
        AtomicBoolean monitorCalled = new AtomicBoolean(false);
        AtomicBoolean ignoredAfterCancelCalled = new AtomicBoolean(false);
        AtomicBoolean receiveCancelledBeforeMonitorCalled = new AtomicBoolean(false);

        ProbeTestEvent probeEvent = new ProbeTestEvent();
        org.bukkit.plugin.RegisteredListener[] listeners = new org.bukkit.plugin.RegisteredListener[]{
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> ((org.bukkit.event.Cancellable) e).setCancelled(true),
                        org.bukkit.event.EventPriority.NORMAL,
                        territoryPlugin,
                        false
                ),
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> selfCalled.set(true),
                        org.bukkit.event.EventPriority.HIGH,
                        selfPlugin,
                        false
                ),
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> craftEngineCalled.set(true),
                        org.bukkit.event.EventPriority.HIGH,
                        craftEnginePlugin,
                        false
                ),
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> ignoredAfterCancelCalled.set(true),
                        org.bukkit.event.EventPriority.HIGHEST,
                        territoryPlugin,
                        true
                ),
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> receiveCancelledBeforeMonitorCalled.set(true),
                        org.bukkit.event.EventPriority.HIGHEST,
                        territoryPlugin,
                        false
                ),
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> monitorCalled.set(true),
                        org.bukkit.event.EventPriority.MONITOR,
                        loggerPlugin,
                        false
                )
        };

        ProtectionService.dispatchPreMonitorListeners(selfPlugin, listeners, probeEvent);
        assertTrue(probeEvent.isCancelled());
        assertFalse(selfCalled.get());
        assertFalse(craftEngineCalled.get());
        assertFalse(ignoredAfterCancelCalled.get());
        assertTrue(receiveCancelledBeforeMonitorCalled.get());
        assertFalse(monitorCalled.get());

        // Even when allowed (not cancelled), MONITOR audit plugins must never be called by probes.
        ProbeTestEvent allowedEvent = new ProbeTestEvent();
        org.bukkit.plugin.RegisteredListener[] allowedOnlyListeners = new org.bukkit.plugin.RegisteredListener[]{
                new org.bukkit.plugin.RegisteredListener(
                        dummyListener,
                        (l, e) -> monitorCalled.set(true),
                        org.bukkit.event.EventPriority.MONITOR,
                        loggerPlugin,
                        true
                )
        };
        ProtectionService.dispatchPreMonitorListeners(selfPlugin, allowedOnlyListeners, allowedEvent);
        assertFalse(allowedEvent.isCancelled());
        assertFalse(monitorCalled.get());
    }

    private static org.bukkit.plugin.Plugin fakePlugin(String name, boolean enabled) {
        return (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.plugin.Plugin.class.getClassLoader(),
                new Class<?>[]{org.bukkit.plugin.Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    case "getLogger" -> Logger.getLogger(name);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                }
        );
    }

    private static final class ProbeTestEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
        private static final org.bukkit.event.HandlerList HANDLERS = new org.bukkit.event.HandlerList();
        private boolean cancelled = false;

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancel) {
            this.cancelled = cancel;
        }

        @Override
        public org.bukkit.event.HandlerList getHandlers() {
            return HANDLERS;
        }
    }

    private static void assertSameOrEquals(Object expected, Object actual) {
        assertEquals(expected, actual);
    }

    @Test
    void slidingSalesTrackerAggregatesAndExpiresWindowAccurately() {
        com.aether.common.metrics.SlidingSalesTracker tracker = new com.aether.common.metrics.SlidingSalesTracker();
        long windowMs = 600_000L; // 10 minutes -> 10s per bucket
        long[] out = new long[2];

        tracker.record(1_000_000L, windowMs, 10, new java.math.BigDecimal("125.50"));
        tracker.record(1_005_000L, windowMs, 5, new java.math.BigDecimal("24.50"));
        tracker.record(1_300_000L, windowMs, 20, new java.math.BigDecimal("500.00"));

        tracker.queryWindow(1_305_000L, windowMs, out);
        assertEquals(0, new java.math.BigDecimal("650.0000").compareTo(
                com.aether.common.metrics.SlidingSalesTracker.fromScaledRevenue(out[0])));
        assertEquals(35L, out[1]);

        // After 10 minutes from the first two sales, only the 1_300_000 sale remains.
        tracker.queryWindow(1_610_000L, windowMs, out);
        assertEquals(0, new java.math.BigDecimal("500.0000").compareTo(
                com.aether.common.metrics.SlidingSalesTracker.fromScaledRevenue(out[0])));
        assertEquals(20L, out[1]);

        // After 10 minutes past the last sale, window returns 0.
        tracker.queryWindow(1_910_000L, windowMs, out);
        assertEquals(0L, out[0]);
        assertEquals(0L, out[1]);

        assertEquals("1.25K", NumberFormatUtil.formatMoney(new java.math.BigDecimal("1250.5"), true));
        assertEquals("1,250.5", NumberFormatUtil.formatExactMoney(new java.math.BigDecimal("1250.50")));
        assertFalse(com.aether.chests.hook.hologram.HologramBridge.NOOP.isAvailable());
    }

    @Test
    void hologramConfigAndPerChestSpecsCompilePrecomputedFastPaths(@TempDir Path dataDir) throws Exception {
        Files.writeString(dataDir.resolve("config.yml"), """
                hologram:
                  enabled: true
                  view-distance: 36.0
                  scan-interval-ticks: 5
                  default-refresh-interval-ticks: 40
                  sales-window-seconds: 300
                """, StandardCharsets.UTF_8);
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("holo.yml"), """
                chests:
                  static_collector:
                    type: CHEST
                    visuals:
                      hologram:
                        enabled: true
                        offset:
                          y: 1.5
                        background-color: 'transparent'
                        lines:
                          - '<gold>Static Collector'
                  custom_storage:
                    type: STORAGE_UNIT
                    visuals:
                      hologram:
                        enabled: true
                        refresh-interval-ticks: 8
                        background-color: '#80112233'
                        icon:
                          enabled: true
                          offset:
                            y: 1.2
                          scale: 0.6
                          hide-when-empty: false
                          empty-material: BARRIER
                        lines:
                          - '<aqua>{item_name} x{amount_formatted}'
                        empty-lines:
                          - '<gray>Empty'
                  custom_seller:
                    type: CHEST
                    sell:
                      enabled: true
                    visuals:
                      hologram:
                        enabled: true
                        refresh-interval-ticks: 15
                        lines:
                          - '<pink>Sales: {sales_window} ({sales_window_minutes}m)'
                  static_icon_storage:
                    type: STORAGE_UNIT
                    visuals:
                      hologram:
                        enabled: true
                        icon:
                          enabled: true
                        lines:
                          - '<yellow>Static Title With Icon'
                """, StandardCharsets.UTF_8);

        List<String> logged = new java.util.ArrayList<>();
        PluginConfig cfg = loadTestConfig(dataDir, n -> null, logged);
        assertTrue(logged.stream().noneMatch(msg -> msg.startsWith("WARNING:") || msg.startsWith("SEVERE:")),
                () -> "Unexpected warnings/errors: " + logged);

        MainConfig.HologramSettings hc = cfg.hologram();
        assertTrue(hc.enabled());
        assertEquals(36.0, hc.viewDistance());
        assertEquals(1296.0, hc.viewDistanceSq());
        assertEquals(3, hc.chunkRadius());
        assertEquals(5, hc.scanIntervalTicks());
        assertEquals(40L, hc.defaultRefreshIntervalTicks());
        assertEquals(300, hc.salesWindowSeconds());
        assertEquals(300_000L, hc.salesWindowMillis());

        var staticIconSpec = cfg.profile("static_icon_storage").visuals().hologram();
        assertTrue(staticIconSpec.enabled());
        assertTrue(staticIconSpec.iconEnabled());
        assertFalse(staticIconSpec.dynamicPlaceholders());
        assertNotNull(staticIconSpec.staticLinesJson());

        // Verify allow-adjacent-special-chests overrides cleanly without warnings.
        Files.writeString(dataDir.resolve("config.yml"), """
                settings:
                  allow-adjacent-special-chests: false
                """, StandardCharsets.UTF_8);
        logged.clear();
        PluginConfig disallowCfg = loadTestConfig(dataDir, n -> null, logged);
        assertFalse(disallowCfg.settings().allowAdjacentSpecialChests());
        assertTrue(logged.stream().noneMatch(msg -> msg.startsWith("WARNING:") || msg.startsWith("SEVERE:")),
                () -> "Unexpected warnings/errors: " + logged);

        var staticSpec = cfg.profile("static_collector").visuals().hologram();
        assertTrue(staticSpec.enabled());
        assertTrue(staticSpec.isPureStaticRuntime());
        assertNotNull(staticSpec.staticLinesJson());
        assertEquals(0, staticSpec.backgroundColor());
        assertEquals(-1L, staticSpec.refreshIntervalTicks());

        var storageSpec = cfg.profile("custom_storage").visuals().hologram();
        assertTrue(storageSpec.enabled());
        assertFalse(storageSpec.isPureStaticRuntime());
        assertTrue(storageSpec.iconEnabled());
        assertTrue(storageSpec.storageUnitPlaceholders());
        assertFalse(storageSpec.salesPlaceholders());
        assertFalse(storageSpec.hideIconWhenEmpty());
        assertEquals(Material.BARRIER, storageSpec.emptyIconMaterial());
        assertEquals(8L, storageSpec.refreshIntervalTicks());
        assertEquals(0x80112233, storageSpec.backgroundColor());
        assertNotNull(storageSpec.staticEmptyLinesJson());

        var sellerSpec = cfg.profile("custom_seller").visuals().hologram();
        assertTrue(sellerSpec.enabled());
        assertFalse(sellerSpec.isPureStaticRuntime());
        assertTrue(sellerSpec.salesPlaceholders());
        assertFalse(sellerSpec.storageUnitPlaceholders());
        assertFalse(sellerSpec.containerPlaceholders());
        assertFalse(sellerSpec.iconEnabled());
        assertEquals(15L, sellerSpec.refreshIntervalTicks());
    }

    @Test
    void aetherConfigTakeoverProvidesPatchMissingAtomicRollbackAndIncrementalDirectoryReload(@TempDir Path dataDir) throws Exception {
        // 1. MessageBundle backed by aether-config PATCH_MISSING + spelling hint + atomic rollback
        Files.createDirectories(dataDir.resolve("lang")); Files.writeString(dataDir.resolve("lang/zh_CN.yml"), """
                # Custom user header comment
                prefix: '<aqua>[AC] '
                common:
                  no-permission: '<prefix><red>Custom denied'
                  no-permision: 'typo'
                """, StandardCharsets.UTF_8);

        ConfigManager manager = PluginConfig.createConfigManager();
        record TestCommon(@com.aether.config.annotation.Default("denied") String noPermission, @com.aether.config.annotation.Default("reloaded") String reloadSuccess) {}
        record TestLang(String prefix, TestCommon common) {}
        var msgHandle = manager.load(TestLang.class, dataDir.resolve("lang/zh_CN.yml"));
        assertFalse(msgHandle.lastDiagnostics().isEmpty());
        assertTrue(msgHandle.lastDiagnostics().formatAll().contains("no-permision"));
        assertTrue(msgHandle.lastDiagnostics().formatAll().contains("no-permission"));

        String patchedMsgYaml = Files.readString(dataDir.resolve("lang/zh_CN.yml"), StandardCharsets.UTF_8);
        assertTrue(patchedMsgYaml.contains("# Custom user header comment"));
        assertTrue(patchedMsgYaml.contains("reload-success:"));
        assertTrue(patchedMsgYaml.contains("Custom denied"));

        MessageBundle msgService = MessageBundle.loadDefault(manager, dataDir, res -> null, null);

        // Break YAML syntax in lang/zh_CN.yml -> atomic reload fails & retains previous snapshot
        Files.createDirectories(dataDir.resolve("lang")); Files.writeString(dataDir.resolve("lang/zh_CN.yml"), "prefix: [unclosed\n", StandardCharsets.UTF_8);
        var badMsgReload = msgHandle.reload();
        assertFalse(badMsgReload.success());
        assertFalse(badMsgReload.changed());
        assertEquals("[AC] Custom denied",
                PlainTextComponentSerializer.plainText().serialize(msgService.deserialize("<prefix><red>Custom denied")));

        // 2. PluginConfig PATCH_MISSING + atomic rollback + DirectoryConfig incremental reload
        Files.writeString(dataDir.resolve("config.yml"), """
                # User preserved comment
                config-version: 1
                settings:
                  suction-interval-ticks: 15
                """, StandardCharsets.UTF_8);
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), """
                prices:
                  DIAMOND: 300.0
                  UNKNOWN_ITEM_XYZ: 5.0
                """, StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("one.yml"), """
                chests:
                  chest_one:
                    type: CHEST
                """, StandardCharsets.UTF_8);

        PluginConfig cfg = loadTestConfig(dataDir, res -> null, null);
        assertEquals(15, cfg.settings().suctionIntervalTicks());
        assertNotNull(cfg.profile("chest_one"));
        assertTrue(cfg.lastDiagnostics().hasWarnings()); // UNKNOWN_ITEM_XYZ

        String patchedCfg = Files.readString(dataDir.resolve("config.yml"), StandardCharsets.UTF_8);
        assertTrue(patchedCfg.contains("# User preserved comment"));
        assertTrue(patchedCfg.contains("allow-adjacent-special-chests: true"));
        assertTrue(patchedCfg.contains("bound-item:"));

        // Break config.yml syntax while adding a new chest file -> config.yml rolls back, new chest still loads
        Files.writeString(dataDir.resolve("config.yml"), "settings:\n  suction-interval-ticks: [broken\n", StandardCharsets.UTF_8);
        Files.writeString(chestsDir.resolve("two.yml"), """
                chests:
                  chest_two:
                    type: STORAGE_UNIT
                """, StandardCharsets.UTF_8);
        PluginConfig.ReloadReport report = cfg.reload();
        assertFalse(report.success());
        assertTrue(report.changed());
        assertEquals(15, cfg.settings().suctionIntervalTicks()); // rolled back safely
        assertNotNull(cfg.profile("chest_two")); // incremental directory reload picked up two.yml
    }

    @Test
    void storageUnitExclusivePlaceholdersWarnOnRegularChestsAndNeverResolveInRegularHolograms(@TempDir Path dataDir) throws Exception {
        assertTrue(com.aether.chests.api.model.HologramSpec.hasStorageUnitPlaceholders("<aqua>{item_name}"));
        assertTrue(com.aether.chests.api.model.HologramSpec.hasStorageUnitPlaceholders("<gold><AMOUNT_FORMATTED>"));
        assertTrue(com.aether.chests.api.model.HologramSpec.hasStorageUnitPlaceholders("<gold>{amount_exact}"));
        assertTrue(com.aether.chests.api.model.HologramSpec.hasStorageUnitPlaceholders("<aqua>{max_amount}"));
        assertFalse(com.aether.chests.api.model.HologramSpec.hasStorageUnitPlaceholders("<gray>{total_items} {occupied_slots}"));
        assertTrue(com.aether.chests.api.model.HologramSpec.hasContainerPlaceholders("<gray>{total_items}"));
        assertTrue(com.aether.chests.api.model.HologramSpec.hasContainerPlaceholders("<gray><occupied_slots>"));

        Files.writeString(dataDir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        Files.createDirectories(dataDir.resolve("settings")); Files.writeString(dataDir.resolve("settings/prices.yml"), "", StandardCharsets.UTF_8);
        Path chestsDir = dataDir.resolve("chests");
        Files.createDirectories(chestsDir);
        Files.writeString(chestsDir.resolve("placeholder_rules.yml"), """
                chests:
                  bad_regular_title:
                    type: CHEST
                    visuals:
                      title: '<gray>{item_name} x{amount_formatted}'
                  bad_regular_holo:
                    type: CHEST
                    visuals:
                      hologram:
                        enabled: true
                        lines:
                          - '<gray>{item_name} {amount_exact}/{max_amount}'
                        empty-lines:
                          - '<gray>Empty {amount_formatted}'
                  good_regular_holo:
                    type: CHEST
                    visuals:
                      title: '<gold>Sell {owner}'
                      hologram:
                        enabled: true
                        lines:
                          - '<gray>{owner} | {total_items} ({occupied_slots})'
                  good_unit:
                    type: STORAGE_UNIT
                    visuals:
                      title: '<aqua>{item_name} x{amount_formatted}'
                      hologram:
                        enabled: true
                        lines:
                          - '<aqua>{item_name} {amount_exact}/{max_amount}'
                  good_linked:
                    type: LINKED_CHEST
                    visuals:
                      title: '<light_purple>{item_name} x{amount_formatted}'
                      hologram:
                        enabled: true
                        override-parent: true
                        lines:
                          - '<light_purple>{item_name}'
                """, StandardCharsets.UTF_8);

        List<String> logged = new java.util.ArrayList<>();
        PluginConfig cfg = loadTestConfig(dataDir, n -> null, logged);

        assertTrue(logged.stream().anyMatch(m -> m.contains("bad_regular_title") && m.contains("visuals.title")));
        assertTrue(logged.stream().anyMatch(m -> m.contains("bad_regular_holo") && m.contains("visuals.hologram.lines")));
        assertTrue(logged.stream().anyMatch(m -> m.contains("bad_regular_holo") && m.contains("visuals.hologram.empty-lines")));
        assertTrue(logged.stream().noneMatch(m -> m.contains("good_regular_holo")));
        assertTrue(logged.stream().noneMatch(m -> m.contains("good_unit")));
        assertTrue(logged.stream().noneMatch(m -> m.contains("good_linked")));

        var badRegularSpec = cfg.profile("bad_regular_holo").visuals().hologram();
        assertTrue(badRegularSpec.storageUnitPlaceholders());
        assertFalse(badRegularSpec.containerPlaceholders());

        var goodRegularSpec = cfg.profile("good_regular_holo").visuals().hologram();
        assertFalse(goodRegularSpec.storageUnitPlaceholders());
        assertTrue(goodRegularSpec.containerPlaceholders());
        assertTrue(goodRegularSpec.ownerPlaceholders());

        // Even if a CHEST hologram contains {item_name}/{amount_*}/{max_amount}, runtime resolver refuses to bind them.
        var combinedSpec = com.aether.chests.api.model.HologramSpec.compile(
                true, false, -1L, 0.0, 1.4, 0.0,
                org.bukkit.entity.Display.Billboard.CENTER, 1.0f, 220, 0x66000000, (byte) 255,
                true, false, false, org.bukkit.entity.TextDisplay.TextAlignment.CENTER, 1.0f,
                false, 0.0, 1.15, 0.0, 0.45f,
                org.bukkit.entity.Display.Billboard.CENTER, org.bukkit.entity.ItemDisplay.ItemDisplayTransform.GROUND,
                true, null,
                List.of("<gray>{owner}|{total_items}|{occupied_slots}|{item_name}|{amount_formatted}|{amount_exact}|{max_amount}"),
                List.of(), List.of(),
                Component::text
        );
        var regularResolver = com.aether.chests.service.HologramService.buildRegularChestTagResolver(
                combinedSpec,
                MainConfig.HologramSettings.DEFAULT,
                true,
                false,
                2500L,
                12,
                "Steve",
                "Steve",
                Component.text("普通箱"),
                0L,
                0L
        );
        MessageBundle msgService = MessageBundle.inMemory(java.util.Map.of(), "<dark_gray>[<aqua>AetherChests</aqua>] ");
        String rendered = PlainTextComponentSerializer.plainText().serialize(
                msgService.deserialize(combinedSpec.lines().get(0), regularResolver)
        );
        assertEquals("Steve|2.5K|12|{item_name}|{amount_formatted}|{amount_exact}|{max_amount}", rendered);
    }

    private static PluginConfig loadTestConfig(Path dataDir) {
        return loadTestConfig(dataDir, res -> null, null);
    }

    private static PluginConfig loadTestConfig(
            Path dataDir,
            ResourceProvider resources,
            @Nullable List<String> capturedDiagnostics
    ) {
        return new PluginConfig(
                PluginConfig.createConfigManager(),
                dataDir,
                resources,
                Component::text,
                (m, spec) -> null,
                diag -> {
                    if (capturedDiagnostics != null) {
                        for (var entry : diag.entries()) {
                            String level = switch (entry.severity()) {
                                case ERROR -> "SEVERE:";
                                case WARN -> "WARNING:";
                                case INFO -> "INFO:";
                            };
                            capturedDiagnostics.add(level + entry.format());
                        }
                    }
                },
                msg -> {}
        );
    }

    private static ChestProfile createSuctionProfile(
            boolean autoSuction,
            boolean suctionChunk,
            int rangeX,
            int rangeY,
            int rangeZ
    ) {
        return new ChestProfile(
                "test",
                ChestType.CHEST,
                ChestProfile.CarrierSpec.defaultVanilla(),
                new ChestProfile.StorageSpec(54, 1, BigInteger.valueOf(-1)),
                new ChestProfile.SuctionSpec(
                        autoSuction,
                        suctionChunk,
                        rangeX,
                        rangeY,
                        rangeZ,
                        ItemMatcher.EMPTY,
                        ItemMatcher.EMPTY
                ),
                ChestProfile.SellSpec.DISABLED,
                ChestProfile.InteractionSpec.DEFAULT,
                new ChestProfile.VisualSpec("<gray>Test", Component.text("Test"), false, List.of(), List.of(), com.aether.chests.api.model.HologramSpec.DISABLED, com.aether.chests.api.model.StorageUnitGuiSpec.DEFAULT)
        );
    }
}
