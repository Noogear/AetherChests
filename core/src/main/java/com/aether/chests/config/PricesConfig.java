package com.aether.chests.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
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

    public record PriceTable(
            Reference2DoubleMap<Material> doublePrices,
            Reference2ObjectMap<Material, BigDecimal> unitPrices
    ) {
        public static final PriceTable EMPTY = new PriceTable(
                Reference2DoubleMaps.emptyMap(),
                Reference2ObjectMaps.emptyMap()
        );
    }
}
