package com.aether.chests.api.sell;

import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;

/**
 * SPI interface for depositing money earned by sell-mode chests.
 */
public interface EconomyDepositProvider {

    boolean deposit(OfflinePlayer owner, String depositMethod, BigDecimal amount);

    default boolean withdraw(OfflinePlayer owner, BigDecimal amount) {
        return false;
    }
}
