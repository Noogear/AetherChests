package com.aetherchests.api.model;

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
        boolean itemPlaceholders,
        boolean salesPlaceholders,
        boolean ownerPlaceholders,
        @Nullable String staticLinesJson,
        @Nullable String staticEmptyLinesJson,
        @Nullable String staticInvalidatedLinesJson
) {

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
                    false, false, false, false,
                    null, null, null
            );
        }

        List<String> safeLines = lines == null ? List.of() : List.copyOf(lines);
        List<String> safeEmptyLines = emptyLines == null ? List.of() : List.copyOf(emptyLines);
        List<String> safeInvalidatedLines = invalidatedLines == null ? List.of() : List.copyOf(invalidatedLines);

        String joinedLines = String.join("\n", safeLines);
        String joinedEmpty = String.join("\n", safeEmptyLines);
        String joinedInvalidated = String.join("\n", safeInvalidatedLines);

        boolean linesItem = hasItemPlaceholders(joinedLines);
        boolean emptyItem = hasItemPlaceholders(joinedEmpty);
        boolean invItem = hasItemPlaceholders(joinedInvalidated);

        boolean linesSales = hasSalesPlaceholders(joinedLines);
        boolean emptySales = hasSalesPlaceholders(joinedEmpty);
        boolean invSales = hasSalesPlaceholders(joinedInvalidated);

        boolean linesOwner = hasOwnerPlaceholders(joinedLines);
        boolean emptyOwner = hasOwnerPlaceholders(joinedEmpty);
        boolean invOwner = hasOwnerPlaceholders(joinedInvalidated);

        boolean linesDynamic = linesItem || linesSales || linesOwner;
        boolean emptyDynamic = emptyItem || emptySales || emptyOwner;
        boolean invDynamic = invItem || invSales || invOwner;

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
                linesItem || emptyItem || invItem,
                linesSales || emptySales || invSales,
                linesOwner || emptyOwner || invOwner,
                staticMain,
                staticEmpty,
                staticInv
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

    public static boolean hasItemPlaceholders(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.contains("{item_name}") || lower.contains("<item_name>")
                || lower.contains("{amount_exact}") || lower.contains("<amount_exact>")
                || lower.contains("{amount_formatted}") || lower.contains("<amount_formatted>")
                || lower.contains("{max_amount}") || lower.contains("<max_amount>")
                || lower.contains("{total_items}") || lower.contains("<total_items>")
                || lower.contains("{occupied_slots}") || lower.contains("<occupied_slots>");
    }

    public static boolean hasSalesPlaceholders(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.contains("{sales_window}") || lower.contains("<sales_window>")
                || lower.contains("{sales_exact}") || lower.contains("<sales_exact>")
                || lower.contains("{sales_items}") || lower.contains("<sales_items>")
                || lower.contains("{sales_window_minutes}") || lower.contains("<sales_window_minutes>");
    }

    public static boolean hasOwnerPlaceholders(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.contains("{owner}") || lower.contains("<owner>")
                || lower.contains("{placer}") || lower.contains("<placer>")
                || lower.contains("{parent_owner}") || lower.contains("<parent_owner>")
                || lower.contains("{parent_name}") || lower.contains("<parent_name>");
    }

    private static String toJson(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }
}
