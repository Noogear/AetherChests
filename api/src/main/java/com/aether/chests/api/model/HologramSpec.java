package com.aether.chests.api.model;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Immutable, precompiled hologram specification attached to {@link ChestProfile.VisualSpec}.
 * Cold-path parsing precomputes all placeholder capability flags and static serialized JSON
 * so runtime rendering and player range checks introduce minimal branching overhead.
 */
public record HologramSpec(
        boolean enabled,
        boolean overrideParent,
        long refreshIntervalTicks,
        double offsetX,
        double offsetY,
        double offsetZ,
        byte billboard,
        float textScale,
        int lineWidth,
        int backgroundColor,
        byte textOpacity,
        byte styleFlags,
        float viewRange,
        boolean iconEnabled,
        double iconOffsetX,
        double iconOffsetY,
        double iconOffsetZ,
        float iconScale,
        byte iconBillboard,
        byte iconDisplayTransform,
        boolean hideIconWhenEmpty,
        @Nullable Material emptyIconMaterial,
        List<String> lines,
        List<String> emptyLines,
        List<String> invalidatedLines,
        boolean dynamicPlaceholders,
        boolean storageUnitPlaceholders,
        boolean containerPlaceholders,
        boolean salesPlaceholders,
        boolean ownerPlaceholders,
        @Nullable String staticLinesJson,
        @Nullable String staticEmptyLinesJson,
        @Nullable String staticInvalidatedLinesJson,
        byte iconMode,
        int blockLight,
        int skyLight,
        float textScaleY,
        float textScaleZ,
        float yaw,
        float pitch,
        double viewDistance
) {

    public enum IconMode {
        FIRST_ITEM,
        MOST_ABUNDANT,
        FIXED
    }

    public HologramSpec(
            boolean enabled,
            boolean overrideParent,
            long refreshIntervalTicks,
            double offsetX,
            double offsetY,
            double offsetZ,
            byte billboard,
            float textScale,
            int lineWidth,
            int backgroundColor,
            byte textOpacity,
            byte styleFlags,
            float viewRange,
            boolean iconEnabled,
            double iconOffsetX,
            double iconOffsetY,
            double iconOffsetZ,
            float iconScale,
            byte iconBillboard,
            byte iconDisplayTransform,
            boolean hideIconWhenEmpty,
            @Nullable Material emptyIconMaterial,
            List<String> lines,
            List<String> emptyLines,
            List<String> invalidatedLines,
            boolean dynamicPlaceholders,
            boolean storageUnitPlaceholders,
            boolean containerPlaceholders,
            boolean salesPlaceholders,
            boolean ownerPlaceholders,
            @Nullable String staticLinesJson,
            @Nullable String staticEmptyLinesJson,
            @Nullable String staticInvalidatedLinesJson
    ) {
        this(
                enabled, overrideParent, refreshIntervalTicks,
                offsetX, offsetY, offsetZ, billboard, textScale, lineWidth, backgroundColor, textOpacity,
                styleFlags, viewRange, iconEnabled, iconOffsetX, iconOffsetY, iconOffsetZ, iconScale,
                iconBillboard, iconDisplayTransform, hideIconWhenEmpty, emptyIconMaterial,
                lines, emptyLines, invalidatedLines, dynamicPlaceholders,
                storageUnitPlaceholders, containerPlaceholders, salesPlaceholders, ownerPlaceholders,
                staticLinesJson, staticEmptyLinesJson, staticInvalidatedLinesJson,
                (byte) 0, -1, -1, textScale, textScale, 0.0f, 0.0f, -1.0
        );
    }

    public IconMode resolvedIconMode() {
        int idx = iconMode & 0xFF;
        IconMode[] values = IconMode.values();
        return idx < values.length ? values[idx] : IconMode.FIRST_ITEM;
    }

    private static final String[] STORAGE_UNIT_TOKENS = {
            "{item_name}", "<item_name>",
            "{amount_exact}", "<amount_exact>",
            "{amount_formatted}", "<amount_formatted>",
            "{max_amount}", "<max_amount>"
    };
    private static final String[] CONTAINER_SUMMARY_TOKENS = {
            "{total_items}", "<total_items>",
            "{occupied_slots}", "<occupied_slots>"
    };
    private static final String[] SALES_TOKENS = {
            "{sales_window}", "<sales_window>",
            "{sales_exact}", "<sales_exact>",
            "{sales_items}", "<sales_items>",
            "{sales_window_minutes}", "<sales_window_minutes>"
    };
    private static final String[] OWNER_TOKENS = {
            "{owner}", "<owner>",
            "{placer}", "<placer>",
            "{parent_owner}", "<parent_owner>",
            "{parent_name}", "<parent_name>"
    };

    public static final int DEFAULT_BACKGROUND_COLOR = 0x40000000;
    public static final byte DEFAULT_TEXT_OPACITY = (byte) -1;
    public static final byte FLAG_SHADOW = 1;
    public static final byte FLAG_SEE_THROUGH = 2;
    public static final byte FLAG_DEFAULT_BACKGROUND = 4;
    public static final byte FLAG_ALIGN_LEFT = 8;
    public static final byte FLAG_ALIGN_RIGHT = 16;

    public static final HologramSpec DISABLED = new HologramSpec(
            false,
            false,
            -1L,
            0.0,
            1.45,
            0.0,
            (byte) Display.Billboard.CENTER.ordinal(),
            1.0f,
            220,
            DEFAULT_BACKGROUND_COLOR,
            DEFAULT_TEXT_OPACITY,
            FLAG_SHADOW,
            1.0f,
            false,
            0.0,
            1.15,
            0.0,
            0.55f,
            (byte) Display.Billboard.CENTER.ordinal(),
            (byte) ItemDisplay.ItemDisplayTransform.GROUND.ordinal(),
            true,
            null,
            List.of(),
            List.of(),
            List.of(),
            false,
            false,
            false,
            false,
            false,
            null,
            null,
            null
    );

    public static HologramSpec compile(
            boolean enabled,
            boolean overrideParent,
            long refreshIntervalTicks,
            double offsetX,
            double offsetY,
            double offsetZ,
            Display.Billboard billboard,
            float textScale,
            int lineWidth,
            int backgroundColor,
            byte textOpacity,
            boolean shadow,
            boolean seeThrough,
            boolean defaultBackground,
            TextDisplay.TextAlignment alignment,
            float viewRange,
            boolean iconEnabled,
            double iconOffsetX,
            double iconOffsetY,
            double iconOffsetZ,
            float iconScale,
            Display.Billboard iconBillboard,
            ItemDisplay.ItemDisplayTransform iconDisplayTransform,
            boolean hideIconWhenEmpty,
            @Nullable Material emptyIconMaterial,
            List<String> lines,
            List<String> emptyLines,
            List<String> invalidatedLines,
            Function<String, Component> componentRenderer
    ) {
        return compile(
                enabled, overrideParent, refreshIntervalTicks,
                offsetX, offsetY, offsetZ, billboard, textScale, lineWidth, backgroundColor, textOpacity,
                shadow, seeThrough, defaultBackground, alignment, viewRange,
                iconEnabled, iconOffsetX, iconOffsetY, iconOffsetZ, iconScale, iconBillboard, iconDisplayTransform,
                hideIconWhenEmpty, emptyIconMaterial, lines, emptyLines, invalidatedLines, componentRenderer,
                IconMode.FIRST_ITEM, -1, -1, textScale, textScale, 0.0f, 0.0f, -1.0
        );
    }

    public static HologramSpec compile(
            boolean enabled,
            boolean overrideParent,
            long refreshIntervalTicks,
            double offsetX,
            double offsetY,
            double offsetZ,
            Display.Billboard billboard,
            float textScale,
            int lineWidth,
            int backgroundColor,
            byte textOpacity,
            boolean shadow,
            boolean seeThrough,
            boolean defaultBackground,
            TextDisplay.TextAlignment alignment,
            float viewRange,
            boolean iconEnabled,
            double iconOffsetX,
            double iconOffsetY,
            double iconOffsetZ,
            float iconScale,
            Display.Billboard iconBillboard,
            ItemDisplay.ItemDisplayTransform iconDisplayTransform,
            boolean hideIconWhenEmpty,
            @Nullable Material emptyIconMaterial,
            List<String> lines,
            List<String> emptyLines,
            List<String> invalidatedLines,
            Function<String, Component> componentRenderer,
            IconMode iconMode,
            int blockLight,
            int skyLight,
            float textScaleY,
            float textScaleZ,
            float yaw,
            float pitch,
            double viewDistance
    ) {
        if (!enabled) {
            return new HologramSpec(
                    false, overrideParent, refreshIntervalTicks,
                    offsetX, offsetY, offsetZ, (byte) billboard.ordinal(), textScale,
                    lineWidth, backgroundColor, textOpacity,
                    packStyleFlags(shadow, seeThrough, defaultBackground, alignment), viewRange,
                    false, iconOffsetX, iconOffsetY, iconOffsetZ, iconScale,
                    (byte) iconBillboard.ordinal(), (byte) iconDisplayTransform.ordinal(),
                    hideIconWhenEmpty, emptyIconMaterial,
                    List.of(), List.of(), List.of(),
                    false, false, false, false, false,
                    null, null, null,
                    (byte) (iconMode != null ? iconMode.ordinal() : 0),
                    blockLight, skyLight, textScaleY, textScaleZ, yaw, pitch, viewDistance
            );
        }

        List<String> safeLines = lines == null ? List.of() : List.copyOf(lines);
        List<String> safeEmptyLines = emptyLines == null ? List.of() : List.copyOf(emptyLines);
        List<String> safeInvalidatedLines = invalidatedLines == null ? List.of() : List.copyOf(invalidatedLines);

        String joinedLines = String.join("\n", safeLines);
        String joinedEmpty = String.join("\n", safeEmptyLines);
        String joinedInvalidated = String.join("\n", safeInvalidatedLines);

        boolean linesStorageUnit = hasStorageUnitPlaceholders(joinedLines);
        boolean emptyStorageUnit = hasStorageUnitPlaceholders(joinedEmpty);
        boolean invStorageUnit = hasStorageUnitPlaceholders(joinedInvalidated);

        boolean linesContainer = hasContainerPlaceholders(joinedLines);
        boolean emptyContainer = hasContainerPlaceholders(joinedEmpty);
        boolean invContainer = hasContainerPlaceholders(joinedInvalidated);

        boolean linesSales = hasSalesPlaceholders(joinedLines);
        boolean emptySales = hasSalesPlaceholders(joinedEmpty);
        boolean invSales = hasSalesPlaceholders(joinedInvalidated);

        boolean linesOwner = hasOwnerPlaceholders(joinedLines);
        boolean emptyOwner = hasOwnerPlaceholders(joinedEmpty);
        boolean invOwner = hasOwnerPlaceholders(joinedInvalidated);

        boolean linesDynamic = linesStorageUnit || linesContainer || linesSales || linesOwner;
        boolean emptyDynamic = emptyStorageUnit || emptyContainer || emptySales || emptyOwner;
        boolean invDynamic = invStorageUnit || invContainer || invSales || invOwner;

        boolean anyMutableDynamic = linesDynamic || emptyDynamic || invDynamic;
        boolean pureStaticLines = !linesDynamic;
        boolean pureStaticEmpty = !emptyDynamic && !safeEmptyLines.isEmpty();
        boolean pureStaticInvalidated = !invDynamic && !safeInvalidatedLines.isEmpty();

        String staticMain = pureStaticLines && !joinedLines.isEmpty()
                ? toJson(componentRenderer.apply(joinedLines))
                : null;
        String staticEmpty = pureStaticEmpty
                ? toJson(componentRenderer.apply(joinedEmpty))
                : null;
        String staticInv = pureStaticInvalidated
                ? toJson(componentRenderer.apply(joinedInvalidated))
                : null;

        byte flags = packStyleFlags(shadow, seeThrough, defaultBackground, alignment);
        return new HologramSpec(
                true,
                overrideParent,
                refreshIntervalTicks,
                offsetX,
                offsetY,
                offsetZ,
                (byte) billboard.ordinal(),
                textScale,
                lineWidth,
                backgroundColor,
                textOpacity,
                flags,
                viewRange,
                iconEnabled,
                iconOffsetX,
                iconOffsetY,
                iconOffsetZ,
                iconScale,
                (byte) iconBillboard.ordinal(),
                (byte) iconDisplayTransform.ordinal(),
                hideIconWhenEmpty,
                emptyIconMaterial,
                safeLines,
                safeEmptyLines,
                safeInvalidatedLines,
                anyMutableDynamic,
                linesStorageUnit || emptyStorageUnit || invStorageUnit,
                linesContainer || emptyContainer || invContainer,
                linesSales || emptySales || invSales,
                linesOwner || emptyOwner || invOwner,
                staticMain,
                staticEmpty,
                staticInv,
                (byte) (iconMode != null ? iconMode.ordinal() : 0),
                blockLight,
                skyLight,
                textScaleY > 0.0f ? textScaleY : textScale,
                textScaleZ > 0.0f ? textScaleZ : textScale,
                yaw,
                pitch,
                viewDistance
        );
    }

    public boolean isPureStaticRuntime() {
        return !dynamicPlaceholders && !iconEnabled && emptyLines.isEmpty() && invalidatedLines.isEmpty();
    }

    public static byte packStyleFlags(
            boolean shadow,
            boolean seeThrough,
            boolean defaultBackground,
            TextDisplay.TextAlignment alignment
    ) {
        byte flags = 0;
        if (shadow) {
            flags |= FLAG_SHADOW;
        }
        if (seeThrough) {
            flags |= FLAG_SEE_THROUGH;
        }
        if (defaultBackground) {
            flags |= FLAG_DEFAULT_BACKGROUND;
        }
        if (alignment == TextDisplay.TextAlignment.LEFT) {
            flags |= FLAG_ALIGN_LEFT;
        } else if (alignment == TextDisplay.TextAlignment.RIGHT) {
            flags |= FLAG_ALIGN_RIGHT;
        }
        return flags;
    }

    public static boolean containsAnyToken(@Nullable String raw, String[] lowerTokens) {
        if (raw == null || raw.isEmpty() || lowerTokens == null || lowerTokens.length == 0) {
            return false;
        }
        if (raw.indexOf('{') < 0 && raw.indexOf('<') < 0) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String token : lowerTokens) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasStorageUnitPlaceholders(@Nullable String raw) {
        return containsAnyToken(raw, STORAGE_UNIT_TOKENS);
    }

    public static boolean hasContainerPlaceholders(@Nullable String raw) {
        return containsAnyToken(raw, CONTAINER_SUMMARY_TOKENS);
    }

    public static boolean hasSalesPlaceholders(@Nullable String raw) {
        return containsAnyToken(raw, SALES_TOKENS);
    }

    public static boolean hasOwnerPlaceholders(@Nullable String raw) {
        return containsAnyToken(raw, OWNER_TOKENS);
    }

    private static String toJson(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }
}
