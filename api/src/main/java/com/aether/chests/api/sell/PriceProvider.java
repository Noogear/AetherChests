package com.aether.chests.api.sell;

import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * SPI interface for resolving sell prices of items inside sell-mode chests.
 * External economy/shop plugins register an implementation via AetherChestsAPI.
 */
@FunctionalInterface
public interface PriceProvider {

    /**
     * Quoted price paired with the actual number of items consumed from the inspected stack.
     */
    record SaleQuote(BigDecimal totalPrice, int consumedAmount) {
    }

    /**
     * Computes the total sell price for the given stack (already taking stack amount into account).
     *
     * @param owner     chest owner
     * @param itemStack item stack to appraise
     * @return price if sellable and positive, empty otherwise
     */
    Optional<BigDecimal> getSellPrice(OfflinePlayer owner, ItemStack itemStack);

    /**
     * Quotes both price and how many items of {@code itemStack} can be sold in this cycle.
     * Override for shop integrations that support partial-stack sales or stock limits.
     */
    default Optional<SaleQuote> quoteSell(OfflinePlayer owner, ItemStack itemStack) {
        return getSellPrice(owner, itemStack)
                .map(price -> new SaleQuote(price, itemStack.getAmount()));
    }

    /**
     * Optional lifecycle hook invoked before scanning a chest.
     */
    default void beginBatch() {
    }

    /**
     * Optional lifecycle hook invoked after scanning a chest.
     */
    default void endBatch() {
    }
}
