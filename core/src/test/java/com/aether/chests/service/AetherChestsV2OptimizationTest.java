package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.ChestManager;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.config.MainConfig;
import com.aether.chests.config.PluginConfig;
import com.aether.protection.RegionIdentity;
import com.aether.protection.RegionQuotaProvider;
import com.aether.protection.RegionQuotaService;
import com.aether.runtime.spatial.BlockPos;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.persistence.PersistentDataContainerView;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AetherChestsV2OptimizationTest {

    private static ChestProfile.SellSpec defaultGuardedSell() {
        return new ChestProfile.SellSpec(
                true, 1.0, "DEFAULT", ItemMatcher.EMPTY, ItemMatcher.EMPTY,
                true, true, true, true, 20, false, 1.0, null
        );
    }

    @Test
    void sellCandidateUsesAllConfiguredComponentGuardsWithoutItemMeta() {
        var sell = defaultGuardedSell();
        var item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.DIAMOND);
        when(item.getAmount()).thenReturn(16);
        try (var components = mockStatic(com.aether.item.ItemComponents.class)) {
            components.when(() -> com.aether.item.ItemComponents.passesSafetyGuards(item, true, true, true, true))
                    .thenReturn(false, true);
            assertFalse(AutoSellService.isSellCandidateAllowed(sell, item));
            assertTrue(AutoSellService.isSellCandidateAllowed(sell, item));
            verify(item, never()).getItemMeta();
        }
    }

    @Test
    void contentRevisionSkipsUnchangedUnsellableAndBackoffResetsOnWake() {
        ChestProfile profile = mock(ChestProfile.class, RETURNS_DEEP_STUBS);
        when(profile.suction().enabled()).thenReturn(false);
        AbstractAetherChest chest = new LinkedAetherChest(null, UUID.randomUUID(), "Tester", new BlockPos("world", 1, 64, 1), profile);

        long rev1 = chest.contentRevision();
        assertFalse(chest.isUnchangedUnsellable(1L));
        chest.markUnsellableSnapshot(rev1, 1L);
        assertTrue(chest.isUnchangedUnsellable(1L));
        assertFalse(chest.isUnchangedUnsellable(2L), "Price epoch bump must invalidate unsellable cache");

        chest.markDirty();
        assertFalse(chest.isUnchangedUnsellable(1L), "Content mutation must invalidate unsellable cache");

        // Exponential backoff progression: 2s -> 10s -> 60s -> 60s
        assertTrue(chest.updateAutoSellStatus("sell.status-bank-full"));
        assertEquals(AbstractAetherChest.MachineStatus.PAUSED_BANK_FULL, chest.machineStatus());
        assertEquals(2L, chest.nextBackoffSeconds());
        assertFalse(chest.updateAutoSellStatus("sell.status-bank-full"));
        assertEquals(10L, chest.nextBackoffSeconds());
        chest.updateAutoSellStatus("sell.status-bank-full");
        assertEquals(60L, chest.nextBackoffSeconds());

        // Owner alert 5-minute cooldown
        assertTrue(chest.shouldAlertOwner(100_000L));
        assertFalse(chest.shouldAlertOwner(200_000L));
        assertTrue(chest.shouldAlertOwner(450_000L));

        // Instant wake resets backoff and unsellable snapshot
        chest.wakeAutoSell();
        assertTrue(chest.tryBeginAutoSell());
        chest.endAutoSell();
    }

    @Test
    void regionQuotaServiceDynamicQuotaAndHologramStatusTokenWork() {
        assertTrue(HologramSpec.hasSalesPlaceholders("<gray>Status: {status}"));
        assertTrue(HologramSpec.hasSalesPlaceholders("<status>"));

        RegionQuotaService quotaService = new RegionQuotaService();
        RegionIdentity island = new RegionIdentity("aethersky", "island-42");
        quotaService.addProvider(new RegionQuotaProvider() {
            @Override
            public RegionIdentity resolveRegion(Location location) {
                return island;
            }

            @Override
            public OptionalInt resolveQuota(RegionIdentity region, String quotaKey) {
                if (island.equals(region) && "sell_chest_slots".equals(quotaKey)) {
                    return OptionalInt.of(6);
                }
                return OptionalInt.empty();
            }
        });

        AetherChestsPlugin plugin = mock(AetherChestsPlugin.class);
        PluginConfig cfg = mock(PluginConfig.class);
        when(plugin.getRegionQuotaService()).thenReturn(quotaService);
        when(plugin.getPluginConfig()).thenReturn(cfg);
        when(cfg.limits()).thenReturn(MainConfig.PlacementLimitSettings.DEFAULT);

        ChestManager mgr = new ChestManager(plugin, null);
        assertEquals(6, mgr.resolveEffectiveRegionLimit(island, true));
        assertEquals(0, mgr.resolveEffectiveRegionLimit(island, false));
    }
}
