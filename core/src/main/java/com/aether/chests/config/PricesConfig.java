package com.aether.chests.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.item.CustomItemRegistry;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Map;

/**
 * Declarative immutable schema for {@code prices.yml} loaded via {@code aether-config}.
 */
@Header({
        "AetherChests 内置价格库",
        "仅作为默认 PriceProvider 实现，外部经济/商店插件可接管"
})
public record PricesConfig(
        @Comment("物品默认售卖单价（键为 Bukkit Material 名称，值为非负数字）")
        PriceTable prices
) {

    public PricesConfig {
        if (prices == null) {
            prices = PriceTable.EMPTY;
        }
    }

    public Map<Material, Double> defaultPrices() {
        return prices.doublePrices();
    }

    public @Nullable BigDecimal unitPrice(@Nullable Material material) {
        return material == null ? null : prices.unitPrices().get(material);
    }

    public @Nullable BigDecimal unitPrice(@Nullable ItemStack itemStack) {
        if (itemStack == null || itemStack.getType().isAir()) {
            return null;
        }
        Map<String, BigDecimal> custom = prices.customUnitPrices();
        if (!custom.isEmpty()) {
            for (Map.Entry<String, BigDecimal> entry : custom.entrySet()) {
                if (CustomItemRegistry.matches(itemStack, entry.getKey())) {
                    return entry.getValue();
                }
            }
        }
        return unitPrice(itemStack.getType());
    }

    public record PriceTable(
            Reference2DoubleMap<Material> doublePrices,
            Reference2ObjectMap<Material, BigDecimal> unitPrices,
            Map<String, BigDecimal> customUnitPrices
    ) {
        public PriceTable(
                Reference2DoubleMap<Material> doublePrices,
                Reference2ObjectMap<Material, BigDecimal> unitPrices
        ) {
            this(doublePrices, unitPrices, Collections.emptyMap());
        }

        public PriceTable {
            customUnitPrices = customUnitPrices == null ? Collections.emptyMap() : Collections.unmodifiableMap(customUnitPrices);
        }

        public static final PriceTable EMPTY = new PriceTable(
                Reference2DoubleMaps.emptyMap(),
                Reference2ObjectMaps.emptyMap(),
                Collections.emptyMap()
        );
    }
}
