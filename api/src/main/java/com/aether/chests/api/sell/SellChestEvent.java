package com.aether.chests.api.sell;

import com.aether.chests.api.chest.AetherChest;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.math.BigDecimal;

/**
 * Fired when a sell-mode chest attempts to sell a single item stack via {@link PriceProvider}.
 */
public class SellChestEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final AetherChest chest;
    private final ItemStack itemStack;
    private final BigDecimal basePrice;
    private double multiplier;
    private int consumedAmount;
    private boolean cancelled;

    public SellChestEvent(AetherChest chest, ItemStack itemStack, BigDecimal basePrice, double multiplier) {
        this(chest, itemStack, basePrice, multiplier, itemStack.getAmount());
    }

    public SellChestEvent(
            AetherChest chest,
            ItemStack itemStack,
            BigDecimal basePrice,
            double multiplier,
            int consumedAmount
    ) {
        this.chest = chest;
        this.itemStack = itemStack;
        this.basePrice = basePrice;
        this.multiplier = Math.max(0.0, multiplier);
        this.consumedAmount = Math.max(0, Math.min(itemStack.getAmount(), consumedAmount));
    }

    public AetherChest getChest() {
        return chest;
    }

    public ItemStack getItemStack() {
        return itemStack;
    }

    public BigDecimal getBasePrice() {
        return basePrice;
    }

    public double getMultiplier() {
        return multiplier;
    }

    public void setMultiplier(double multiplier) {
        this.multiplier = Math.max(0.0, multiplier);
    }

    public BigDecimal getFinalPrice() {
        return basePrice.multiply(BigDecimal.valueOf(multiplier));
    }

    public int getConsumedAmount() {
        return consumedAmount;
    }

    public void setConsumedAmount(int consumedAmount) {
        this.consumedAmount = Math.max(0, Math.min(itemStack.getAmount(), consumedAmount));
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
