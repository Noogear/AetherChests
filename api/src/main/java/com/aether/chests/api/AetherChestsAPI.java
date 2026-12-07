package com.aether.chests.api;

import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.hook.StackerProvider;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.sell.EconomyDepositProvider;
import com.aether.chests.api.sell.PriceProvider;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Objects;

/**
 * Public API entry point for AetherChests.
 */
public final class AetherChestsAPI {

    private static volatile Provider provider;

    private AetherChestsAPI() {
    }

    public static void registerProvider(Provider instance) {
        provider = Objects.requireNonNull(instance, "provider");
    }

    public static void unregisterProvider() {
        provider = null;
    }

    private static Provider requireProvider() {
        Provider current = provider;
        if (current == null) {
            throw new IllegalStateException("AetherChests API is not initialized.");
        }
        return current;
    }

    public static @Nullable AetherChest getChest(Location location) {
        Provider current = provider;
        return current == null ? null : current.getChest(location);
    }

    public static @Nullable ChestProfile getChestProfile(String id) {
        return requireProvider().getChestProfile(id);
    }

    public static @Nullable ChestProfile getChestProfile(ItemStack itemStack) {
        return requireProvider().getChestProfile(itemStack);
    }

    public static Collection<ChestProfile> getAllChestProfiles() {
        return requireProvider().getAllChestProfiles();
    }

    public static void setPriceProvider(PriceProvider priceProvider) {
        requireProvider().setPriceProvider(Objects.requireNonNull(priceProvider, "priceProvider"));
    }

    public static PriceProvider getPriceProvider() {
        return requireProvider().getPriceProvider();
    }

    public static void setEconomyDepositProvider(EconomyDepositProvider depositProvider) {
        requireProvider().setEconomyDepositProvider(Objects.requireNonNull(depositProvider, "depositProvider"));
    }

    public static EconomyDepositProvider getEconomyDepositProvider() {
        return requireProvider().getEconomyDepositProvider();
    }

    public static void setStackerProvider(StackerProvider stackerProvider) {
        requireProvider().setStackerProvider(Objects.requireNonNull(stackerProvider, "stackerProvider"));
    }

    public static StackerProvider getStackerProvider() {
        return requireProvider().getStackerProvider();
    }

    public interface Provider {

        @Nullable AetherChest getChest(Location location);

        @Nullable ChestProfile getChestProfile(String id);

        @Nullable ChestProfile getChestProfile(ItemStack itemStack);

        Collection<ChestProfile> getAllChestProfiles();

        void setPriceProvider(PriceProvider priceProvider);

        PriceProvider getPriceProvider();

        void setEconomyDepositProvider(EconomyDepositProvider depositProvider);

        EconomyDepositProvider getEconomyDepositProvider();

        void setStackerProvider(StackerProvider stackerProvider);

        StackerProvider getStackerProvider();
    }
}
