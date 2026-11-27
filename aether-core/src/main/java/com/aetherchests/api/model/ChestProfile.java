package com.aetherchests.api.model;

import com.aetherchests.api.chest.ChestType;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;

/**
 * Immutable structured configuration profile describing a custom chest definition.
 */
public record ChestProfile(
        String id,
        ChestType chestType,
        CarrierSpec carrier,
        StorageSpec storage,
        SuctionSpec suction,
        SellSpec sell,
        InteractionSpec interaction,
        VisualSpec visuals
) {

    public static final NamespacedKey CHEST_PROFILE_KEY = new NamespacedKey("aetherchests", "chest_id");
    public static final NamespacedKey CHEST_TYPE_KEY = new NamespacedKey("aetherchests", "chest_type");
    public static final NamespacedKey LINKED_PARENT_KEY = new NamespacedKey("aetherchests", "linked_parent");

    public record CarrierSpec(
            Material itemMaterial,
            @Nullable ItemStack itemTemplate,
            @Nullable String craftEngineItemId,
            boolean inheritParentItem,
            Material blockMaterial,
            @Nullable String craftEngineBlockId,
            boolean overrideParentBlock
    ) {
        public static CarrierSpec defaultVanilla() {
            return new CarrierSpec(
                    Material.CHEST,
                    null,
                    null,
                    false,
                    Material.CHEST,
                    null,
                    false
            );
        }

        public boolean hasCustomBlock() {
            return craftEngineBlockId != null && !craftEngineBlockId.isBlank();
        }
    }

    public record StorageSpec(
            int defaultSize,
            int defaultPages,
            BigInteger maxAmount
    ) {
    }

    public record SuctionSpec(
            boolean enabled,
            boolean chunk,
            int rangeX,
            int rangeY,
            int rangeZ,
            ItemMatcher whitelist,
            ItemMatcher blacklist
    ) {
        public static final SuctionSpec DISABLED = new SuctionSpec(
                false, false, 0, 0, 0, ItemMatcher.EMPTY, ItemMatcher.EMPTY
        );
    }

    public record SellSpec(
            boolean enabled,
            double multiplier,
            String depositMethod
    ) {
        public static final SellSpec DISABLED = new SellSpec(false, 1.0, "DEFAULT");
    }

    public record InteractionSpec(
            boolean autoCollect,
            boolean hasSignal,
            boolean allowInput,
            boolean allowOutput
    ) {
        public static final InteractionSpec DEFAULT = new InteractionSpec(false, true, true, true);
    }

    public record VisualSpec(
            String titleMiniMessage,
            Component titleComponent,
            boolean overrideParentParticles,
            List<ParticleSpec> idleParticles,
            List<ParticleSpec> openParticles,
            HologramSpec hologram
    ) {
        public VisualSpec(
                String titleMiniMessage,
                Component titleComponent,
                boolean overrideParentParticles,
                List<ParticleSpec> idleParticles,
                List<ParticleSpec> openParticles
        ) {
            this(titleMiniMessage, titleComponent, overrideParentParticles, idleParticles, openParticles, HologramSpec.DISABLED);
        }
    }

    public ItemStack createItemStack(int amount) {
        if (carrier.itemTemplate() == null) {
            throw new IllegalStateException("Chest profile '" + id + "' has no materialized itemTemplate.");
        }
        return tagItemStack(carrier.itemTemplate(), amount);
    }

    public ItemStack tagItemStack(ItemStack baseItem, int amount) {
        ItemStack item = baseItem.clone();
        item.setAmount(Math.max(1, amount));
        item.editPersistentDataContainer(pdc -> {
            pdc.set(CHEST_PROFILE_KEY, PersistentDataType.STRING, id);
            pdc.set(CHEST_TYPE_KEY, PersistentDataType.STRING, chestType.name());
        });
        return item;
    }

    public Component displayName() {
        ItemStack template = carrier.itemTemplate();
        return template != null ? template.displayName() : Component.text(id);
    }
}
