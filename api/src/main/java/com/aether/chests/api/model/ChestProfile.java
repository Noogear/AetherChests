package com.aether.chests.api.model;

import com.aether.chests.api.chest.ChestType;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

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
            boolean overrideParentBlock,
            int defaultItemAmount
    ) {
        public CarrierSpec(
                Material itemMaterial,
                @Nullable ItemStack itemTemplate,
                @Nullable String craftEngineItemId,
                boolean inheritParentItem,
                Material blockMaterial,
                @Nullable String craftEngineBlockId,
                boolean overrideParentBlock
        ) {
            this(itemMaterial, itemTemplate, craftEngineItemId, inheritParentItem, blockMaterial, craftEngineBlockId, overrideParentBlock, 1);
        }

        public CarrierSpec {
            if (defaultItemAmount < 1) {
                defaultItemAmount = 1;
            }
        }

        public static CarrierSpec defaultVanilla() {
            return new CarrierSpec(
                    Material.CHEST,
                    null,
                    null,
                    false,
                    Material.CHEST,
                    null,
                    false,
                    1
            );
        }

        public boolean hasCustomBlock() {
            return craftEngineBlockId != null && !craftEngineBlockId.isBlank();
        }
    }

    public record StorageSpec(
            int defaultSize,
            int defaultPages,
            BigInteger maxAmount,
            boolean keepContentsOnBreak,
            long comparatorFullAmount,
            boolean defaultVoidExcess,
            boolean defaultItemLock,
            ItemMatcher depositWhitelist,
            ItemMatcher depositBlacklist
    ) {
        public StorageSpec(int defaultSize, int defaultPages, BigInteger maxAmount) {
            this(defaultSize, defaultPages, maxAmount, false, -1L, false, false, ItemMatcher.EMPTY, ItemMatcher.EMPTY);
        }

        public StorageSpec {
            if (depositWhitelist == null) {
                depositWhitelist = ItemMatcher.EMPTY;
            }
            if (depositBlacklist == null) {
                depositBlacklist = ItemMatcher.EMPTY;
            }
        }
    }

    public record SuctionSpec(
            boolean enabled,
            boolean chunk,
            int rangeX,
            int rangeY,
            int rangeZ,
            ItemMatcher whitelist,
            ItemMatcher blacklist,
            int intervalTicks,
            int maxItemsPerCycle,
            int minItemAgeTicks
    ) {
        public SuctionSpec(
                boolean enabled,
                boolean chunk,
                int rangeX,
                int rangeY,
                int rangeZ,
                ItemMatcher whitelist,
                ItemMatcher blacklist
        ) {
            this(enabled, chunk, rangeX, rangeY, rangeZ, whitelist, blacklist, 0, 0, 0);
        }

        public SuctionSpec {
            if (whitelist == null) {
                whitelist = ItemMatcher.EMPTY;
            }
            if (blacklist == null) {
                blacklist = ItemMatcher.EMPTY;
            }
        }

        public static final SuctionSpec DISABLED = new SuctionSpec(
                false, false, 0, 0, 0, ItemMatcher.EMPTY, ItemMatcher.EMPTY, 0, 0, 0
        );
    }

    public record SellSpec(
            boolean enabled,
            double multiplier,
            String depositMethod,
            ItemMatcher whitelist,
            ItemMatcher blacklist,
            boolean skipNamedItems,
            boolean skipEnchantedItems,
            boolean skipLoreItems,
            boolean skipCustomItems,
            int intervalTicks,
            boolean onlineOnly,
            double offlineMultiplier,
            @Nullable String command
    ) {
        public SellSpec(
                boolean enabled,
                double multiplier,
                String depositMethod,
                ItemMatcher whitelist,
                ItemMatcher blacklist,
                boolean skipNamedItems,
                boolean skipEnchantedItems,
                boolean skipLoreItems,
                boolean skipCustomItems
        ) {
            this(enabled, multiplier, depositMethod, whitelist, blacklist, skipNamedItems, skipEnchantedItems, skipLoreItems, skipCustomItems, 0, false, 1.0, null);
        }

        public SellSpec {
            if (depositMethod == null || depositMethod.isBlank()) {
                depositMethod = "DEFAULT";
            }
            if (whitelist == null) {
                whitelist = ItemMatcher.EMPTY;
            }
            if (blacklist == null) {
                blacklist = ItemMatcher.EMPTY;
            }
            offlineMultiplier = Math.max(0.0, offlineMultiplier);
            command = (command != null && !command.isBlank()) ? command.trim() : null;
        }

        public static final SellSpec DISABLED = new SellSpec(
                false, 1.0, "DEFAULT", ItemMatcher.EMPTY, ItemMatcher.EMPTY, true, true, true, true, 0, false, 1.0, null
        );
    }

    public record InteractionSpec(
            boolean autoCollect,
            boolean hasSignal,
            boolean allowInput,
            boolean allowOutput,
            boolean linkable,
            @Nullable String placePermission,
            @Nullable String openPermission,
            @Nullable String usePermission,
            @Nullable Set<BlockFace> allowInputFaces,
            @Nullable Set<BlockFace> allowOutputFaces
    ) {
        public static final InteractionSpec DEFAULT = new InteractionSpec(
                false, true, true, true, true, null, null, null, null, null
        );

        public InteractionSpec(boolean autoCollect, boolean hasSignal, boolean allowInput, boolean allowOutput) {
            this(autoCollect, hasSignal, allowInput, allowOutput, true, null, null, null, null, null);
        }

        public InteractionSpec(
                boolean autoCollect,
                boolean hasSignal,
                boolean allowInput,
                boolean allowOutput,
                boolean linkable,
                @Nullable String placePermission,
                @Nullable String openPermission
        ) {
            this(autoCollect, hasSignal, allowInput, allowOutput, linkable, placePermission, openPermission, null, null, null);
        }

        public InteractionSpec {
            placePermission = (placePermission != null && !placePermission.isBlank()) ? placePermission.trim() : null;
            openPermission = (openPermission != null && !openPermission.isBlank()) ? openPermission.trim() : null;
            usePermission = (usePermission != null && !usePermission.isBlank()) ? usePermission.trim() : null;
            allowInputFaces = (allowInputFaces == null || allowInputFaces.isEmpty())
                    ? null
                    : Set.copyOf(EnumSet.copyOf(allowInputFaces));
            allowOutputFaces = (allowOutputFaces == null || allowOutputFaces.isEmpty())
                    ? null
                    : Set.copyOf(EnumSet.copyOf(allowOutputFaces));
        }

        public boolean isInputAllowed(@Nullable BlockFace face) {
            if (!allowInput) {
                return false;
            }
            return face == null || allowInputFaces == null || allowInputFaces.isEmpty() || allowInputFaces.contains(face);
        }

        public boolean isOutputAllowed(@Nullable BlockFace face) {
            if (!allowOutput) {
                return false;
            }
            return face == null || allowOutputFaces == null || allowOutputFaces.isEmpty() || allowOutputFaces.contains(face);
        }
    }

    public record NavigationBarSpec(
            boolean enabled,
            int prevSlot,
            int infoSlot,
            int nextSlot,
            Material fillerMaterial,
            Material prevMaterial,
            Material infoMaterial,
            Material nextMaterial,
            String prevName,
            String infoName,
            List<String> infoLore,
            String nextName
    ) {
        public static final NavigationBarSpec DISABLED = new NavigationBarSpec(
                false, 3, 4, 5,
                Material.BLACK_STAINED_GLASS_PANE, Material.ARROW, Material.PAPER, Material.ARROW,
                "<yellow>◀ 上一页", "<aqua>第 <white>{page}</white> / <white>{pages}</white> 页",
                List.of("<gray>点击左右箭头或箱外区域翻页"), "<yellow>下一页 ▶"
        );

        public NavigationBarSpec {
            prevSlot = Math.max(0, Math.min(8, prevSlot));
            infoSlot = Math.max(0, Math.min(8, infoSlot));
            nextSlot = Math.max(0, Math.min(8, nextSlot));
            if (fillerMaterial == null) fillerMaterial = Material.BLACK_STAINED_GLASS_PANE;
            if (prevMaterial == null) prevMaterial = Material.ARROW;
            if (infoMaterial == null) infoMaterial = Material.PAPER;
            if (nextMaterial == null) nextMaterial = Material.ARROW;
            if (prevName == null) prevName = DISABLED.prevName();
            if (infoName == null) infoName = DISABLED.infoName();
            infoLore = infoLore != null ? List.copyOf(infoLore) : List.of();
            if (nextName == null) nextName = DISABLED.nextName();
        }
    }

    public record VisualSpec(
            String titleMiniMessage,
            Component titleComponent,
            boolean overrideParentParticles,
            List<ParticleSpec> idleParticles,
            List<ParticleSpec> openParticles,
            HologramSpec hologram,
            StorageUnitGuiSpec gui,
            NavigationBarSpec navigationBar
    ) {
        public VisualSpec(
                String titleMiniMessage,
                Component titleComponent,
                boolean overrideParentParticles,
                List<ParticleSpec> idleParticles,
                List<ParticleSpec> openParticles,
                HologramSpec hologram,
                StorageUnitGuiSpec gui
        ) {
            this(titleMiniMessage, titleComponent, overrideParentParticles, idleParticles, openParticles, hologram, gui, NavigationBarSpec.DISABLED);
        }

        public VisualSpec {
            if (gui == null) gui = StorageUnitGuiSpec.DEFAULT;
            if (navigationBar == null) navigationBar = NavigationBarSpec.DISABLED;
        }
    }

    public ItemStack createItemStack(int amount) {
        if (carrier.itemTemplate() == null) {
            throw new IllegalStateException("Chest profile '" + id + "' has no materialized itemTemplate.");
        }
        int effectiveAmount = amount > 0 ? amount : carrier.defaultItemAmount();
        return tagItemStack(carrier.itemTemplate(), effectiveAmount);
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
