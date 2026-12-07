package com.aether.chests.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.item.LocalItemPriceTable;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Declarative immutable schema for {@code prices.yml} loaded via {@code aether-config}.
 */
@Header({
        "AetherChests 内置售卖价格表",
        "配置单个物品的默认售卖单价；外部商店/经济插件接入后可自动覆盖此表"
})
public record PricesConfig(
        @Comment({
                "单个物品的默认售卖单价（需 > 0 才可售卖；设为 0 或未配置的物品不会被自动出售）",
                "实际售卖金额 = 单价 × 数量 × 售卖箱的 sell.multiplier 倍率",
                "支持原版物品材质名及自定义物品前缀（craftengine:/ce:、itemsadder:/ia:、nexo:、oraxen:）"
        })
        LocalItemPriceTable prices
) {

    public PricesConfig {
        if (prices == null) {
            prices = LocalItemPriceTable.EMPTY;
        }
    }

    public Map<Material, Double> defaultPrices() {
        return prices.vanillaDoubles();
    }

    public @Nullable BigDecimal unitPrice(@Nullable Material material) {
        return prices.unitPrice(material);
    }

    public @Nullable BigDecimal unitPrice(@Nullable ItemStack itemStack) {
        return prices.unitPrice(itemStack);
    }
}
