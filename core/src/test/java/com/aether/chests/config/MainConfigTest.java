package com.aether.chests.config;

import com.aether.database.DatabaseConfig;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MainConfigTest {

    @Test
    void defaultDatabaseConfigUsesPluginSpecificTablePrefix() {
        DatabaseConfig db = DatabaseConfig.defaults("aetherchests");
        assertEquals("aetherchests_", db.tablePrefix());
        assertEquals("SQLITE", db.normalizedType());
        assertTrue(db.maxPoolSize() >= 1);
    }

    @Test
    void nullTablePrefixFallsBackToAetherChestsPrefix() {
        DatabaseConfig db = new DatabaseConfig(null, null, null, 0, null, null, null, null, false, true, 0, -1L);
        assertEquals("aether_", db.tablePrefix());
        assertEquals("127.0.0.1", db.host());
        assertEquals("aether", db.database());
    }

    @Test
    void visualsGuiParsesForStorageUnitAndWarnsOnChestType() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: CHEST
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                visuals:
                  title: "<gray>Normal"
                  gui:
                    empty-display-item:
                      material: BARRIER
                """;
        var sec = cm.parseSection("test-chest.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("bad_gui", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        assertTrue(diag.hasWarnings(), "Expected warning when visuals.gui is configured on CHEST type");
        assertTrue(diag.formatAll().contains("only supported for STORAGE_UNIT"));
    }

    @Test
    void sellEnabledWarnsOnNonChestType() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: STORAGE_UNIT
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                sell:
                  enabled: true
                  multiplier: 1.5
                """;
        var sec = cm.parseSection("test-sell.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("bad_sell", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        assertFalse(parsed.get().sell().enabled());
        assertTrue(diag.hasWarnings(), "Expected warning when sell.enabled=true on STORAGE_UNIT");
        assertTrue(diag.formatAll().contains("auto-sell is only supported for CHEST"));
    }

    @Test
    void storageUnitGuiItemSpecsSupportExtendedEmptyFieldsAndRejectFilledGlow() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: STORAGE_UNIT
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                visuals:
                  title: "<gray>Storage"
                  gui:
                    empty-display-item:
                      material: PLAYER_HEAD
                      head: "MHF_Chest"
                      color: "#38bdf8"
                      item-flags:
                        - HIDE_ATTRIBUTES
                    filled-display-item:
                      name: "<aqua>{item_name}"
                      lore:
                        - "<gray>{amount_exact}"
                      glow: true
                """;
        var sec = cm.parseSection("test-storage-gui.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("custom_storage", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        var empty = parsed.get().visuals().gui().emptyDisplayItem();
        assertEquals("MHF_Chest", empty.head());
        assertEquals("#38bdf8", empty.color());
        assertEquals(java.util.List.of("HIDE_ATTRIBUTES"), empty.itemFlags());
        assertTrue(diag.hasWarnings(), "Expected unknown-key warning for filled-display-item.glow");
        assertTrue(diag.formatAll().contains("glow"));
    }

    @Test
    void sellSpecParsesSafetyGuardsAndFilters() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: CHEST
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                sell:
                  enabled: true
                  multiplier: 1.25
                  whitelist:
                    - DIAMOND
                  blacklist:
                    - BEDROCK
                  skip-named-items: true
                  skip-enchanted-items: false
                  skip-lore-items: true
                  skip-custom-items: true
                """;
        var sec = cm.parseSection("test-sell-guards.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("guarded_sell", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        assertFalse(diag.hasWarnings());
        var sell = parsed.get().sell();
        assertTrue(sell.enabled());
        assertEquals(1.25, sell.multiplier());
        assertTrue(sell.whitelist().matches(org.bukkit.Material.DIAMOND));
        assertFalse(sell.whitelist().matches(org.bukkit.Material.COBBLESTONE));
        assertTrue(sell.blacklist().matches(org.bukkit.Material.BEDROCK));
        assertTrue(sell.skipNamedItems());
        assertFalse(sell.skipEnchantedItems());
        assertTrue(sell.skipLoreItems());
        assertTrue(sell.skipCustomItems());
    }

    @Test
    void extendedProfileFieldsParseCleanlyWithoutWarnings() {
        var cm = PluginConfig.createConfigManager();
        var unitDiag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String unitYaml = """
                type: STORAGE_UNIT
                carrier:
                  item:
                    material: BARREL
                    amount: 4
                  block:
                    material: BARREL
                storage:
                  max-amount: 1000000
                  comparator-full-amount: 50000
                  keep-contents-on-break: true
                  void-excess: true
                  item-lock: true
                  whitelist:
                    - DIAMOND
                  blacklist:
                    - BEDROCK
                suction:
                  enabled: true
                  interval-ticks: 15
                  max-items-per-cycle: 32
                  min-item-age-ticks: 20
                interaction:
                  use-permission: "custom.use"
                  allow-input-faces: [UP, NORTH]
                  allow-output-faces: [DOWN]
                visuals:
                  title: "<gray>Extended"
                  hologram:
                    enabled: true
                    icon:
                      enabled: true
                      mode: MOST_ABUNDANT
                    view-distance: 18.0
                    yaw: 45.0
                    pitch: -15.0
                    block-light: 12
                    sky-light: 15
                    text-scale-y: 1.25
                    text-scale-z: 1.1
                  gui:
                    empty-display-item:
                      material: "craftengine:custom:empty_slot"
                    quick-buttons:
                      "0":
                        action: DEPOSIT_ALL
                        material: HOPPER
                        name: "<green>Deposit All"
                """;
        var unitSec = cm.parseSection("test-extended-unit.yml", new java.io.StringReader(unitYaml), unitDiag);
        var parsedUnit = ChestProfileParser.parse("ext_unit", unitSec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsedUnit.isPresent());
        assertFalse(unitDiag.hasWarnings(), () -> "Unexpected diagnostics: " + unitDiag.formatAll());

        var unit = parsedUnit.get();
        assertEquals(4, unit.carrier().defaultItemAmount());
        assertEquals(50000L, unit.storage().comparatorFullAmount());
        assertTrue(unit.storage().keepContentsOnBreak());
        assertTrue(unit.storage().defaultVoidExcess());
        assertTrue(unit.storage().defaultItemLock());
        assertTrue(unit.storage().depositWhitelist().matches(org.bukkit.Material.DIAMOND));
        assertTrue(unit.storage().depositBlacklist().matches(org.bukkit.Material.BEDROCK));
        assertEquals(15, unit.suction().intervalTicks());
        assertEquals(32, unit.suction().maxItemsPerCycle());
        assertEquals(20, unit.suction().minItemAgeTicks());
        assertEquals("custom.use", unit.interaction().usePermission());
        assertTrue(unit.interaction().isInputAllowed(org.bukkit.block.BlockFace.UP));
        assertFalse(unit.interaction().isInputAllowed(org.bukkit.block.BlockFace.SOUTH));
        assertTrue(unit.interaction().isOutputAllowed(org.bukkit.block.BlockFace.DOWN));
        assertFalse(unit.interaction().isOutputAllowed(org.bukkit.block.BlockFace.UP));
        assertEquals(com.aether.chests.api.model.HologramSpec.IconMode.MOST_ABUNDANT, unit.visuals().hologram().resolvedIconMode());
        assertEquals(18.0, unit.visuals().hologram().viewDistance());
        assertEquals(45.0f, unit.visuals().hologram().yaw());
        assertEquals(-15.0f, unit.visuals().hologram().pitch());
        assertEquals(12, unit.visuals().hologram().blockLight());
        assertEquals(15, unit.visuals().hologram().skyLight());
        assertEquals(1.25f, unit.visuals().hologram().textScaleY());
        assertEquals("craftengine:custom:empty_slot", unit.visuals().gui().emptyDisplayItem().material());
        assertEquals(1, unit.visuals().gui().quickButtons().size());
        assertEquals(com.aether.chests.api.model.StorageUnitGuiSpec.ButtonAction.DEPOSIT_ALL,
                unit.visuals().gui().quickButtons().get(0).action());
        assertEquals("HOPPER", unit.visuals().gui().quickButtons().get(0).item().material());

        var chestDiag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String chestYaml = """
                type: CHEST
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                sell:
                  enabled: true
                  deposit-method: COMMAND
                  command: "eco give {player} {amount}"
                  interval-ticks: 40
                  online-only: true
                  offline-multiplier: 0.5
                visuals:
                  title: "<gray>Extended Chest"
                  navigation-bar:
                    enabled: true
                    filler-material: BLACK_STAINED_GLASS_PANE
                    prev-slot: 0
                    info-slot: 4
                    next-slot: 8
                """;
        var chestSec = cm.parseSection("test-extended-chest.yml", new java.io.StringReader(chestYaml), chestDiag);
        var parsedChest = ChestProfileParser.parse("ext_chest", chestSec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsedChest.isPresent());
        assertFalse(chestDiag.hasWarnings(), () -> "Unexpected diagnostics: " + chestDiag.formatAll());
        var chest = parsedChest.get();
        assertEquals(40, chest.sell().intervalTicks());
        assertTrue(chest.sell().onlineOnly());
        assertEquals(0.5, chest.sell().offlineMultiplier());
        assertEquals("eco give {player} {amount}", chest.sell().command());
        assertTrue(chest.visuals().navigationBar().enabled());
        assertEquals(0, chest.visuals().navigationBar().prevSlot());
    }

    @Test
    void mainConfigParsesExtendedNumberFormatSoundsAndLinkedTriggers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        var cm = PluginConfig.createConfigManager();
        String yaml = """
                settings:
                  suction-particle: "END_ROD;5;0.1;0.02"
                  min-sell-notify-amount: 125.5
                  max-sell-notify-lines: 6
                  require-sneak-break-non-empty-storage: true
                linked-chest:
                  bind-trigger: SNEAK_LEFT_CLICK
                  unbind-trigger: SNEAK_RIGHT_CLICK
                  allow-rebind: false
                  bound-item:
                    material: ENDER_CHEST
                    custom-model-data: {floats: [42.0]}
                number-format:
                  locale: "zh_CN"
                  compact: true
                  precision: 1
                  compact-step: 10000
                  currency-symbol: "¥"
                sounds:
                  chest-open: "block.barrel.open;BLOCKS;0.7;1.1"
                  chest-close: "block.barrel.close;BLOCKS;0.7;0.9"
                """;
        java.nio.file.Path cfgFile = tempDir.resolve("config.yml");
        java.nio.file.Files.writeString(cfgFile, yaml, java.nio.charset.StandardCharsets.UTF_8);
        var handle = cm.load(MainConfig.class, cfgFile);
        var diag = handle.lastDiagnostics();
        MainConfig parsed = handle.get();
        assertFalse(diag.hasWarnings(), () -> "Unexpected diagnostics: " + diag.formatAll());
        assertEquals("END_ROD", parsed.settings().suctionParticle().type());
        assertEquals(125.5, parsed.settings().minSellNotifyAmount());
        assertEquals(6, parsed.settings().maxSellNotifyLines());
        assertTrue(parsed.settings().requireSneakBreakNonEmptyStorage());
        assertEquals(MainConfig.BindTrigger.SNEAK_LEFT_CLICK, parsed.linkedChest().bindTrigger());
        assertEquals(MainConfig.BindTrigger.SNEAK_RIGHT_CLICK, parsed.linkedChest().unbindTrigger());
        assertFalse(parsed.linkedChest().allowRebind());
        assertEquals("ENDER_CHEST", parsed.linkedChest().boundItem().material());
        assertEquals(List.of(42.0f), parsed.linkedChest().boundItem().customModelData().floats());
        assertEquals(10_000L, parsed.numberFormat().compactStep());
        assertEquals("¥", parsed.numberFormat().currencySymbol());
        assertFalse(parsed.sounds().chestOpen().isSilent());
        assertEquals("block.barrel.open", parsed.sounds().chestOpen().key());
    }
}
