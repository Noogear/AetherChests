package com.aether.chests.api.model;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Immutable 5-slot Hopper GUI display configuration embedded under {@code visuals.gui}
 * exclusively for {@code STORAGE_UNIT} chest profiles.
 * Supports both vanilla {@code Material} names and custom item specs ({@code ce:} / {@code ia:} / {@code nexo:} / {@code oraxen:}).
 */
public record StorageUnitGuiSpec(
        EmptyDisplaySpec emptyDisplayItem,
        FilledDisplaySpec filledDisplayItem,
        Map<Integer, QuickButtonSpec> quickButtons
) {
    public enum ButtonAction {
        NONE,
        DEPOSIT_ALL,
        TOGGLE_ITEM_LOCK,
        TOGGLE_VOID_EXCESS,
        STATS
    }

    public static final EmptyDisplaySpec DEFAULT_EMPTY = new EmptyDisplaySpec(
            "BLACK_STAINED_GLASS_PANE",
            "<gray>空存储单元",
            List.of(
                    "<dark_gray>────────────────────",
                    "<gray>当前状态: <yellow>未绑定物品",
                    "<gray>已存数量: <white>0 <gray>/ <aqua>{max_amount}</aqua>",
                    "<dark_gray>────────────────────",
                    "<green>点击中间格或 Shift+点击背包物品存入"
            ),
            false,
            false,
            null,
            null,
            null,
            null,
            List.of()
    );

    public static final FilledDisplaySpec DEFAULT_FILLED = new FilledDisplaySpec(
            "<aqua>{item_name} <dark_gray>| <gold>存储单元",
            List.of(
                    "<dark_gray>────────────────────",
                    "<gray>精确数量: <gold>{amount_exact}",
                    "<gray>简写数量: <yellow>{amount_formatted}",
                    "<gray>存储上限: <aqua>{max_amount}",
                    "<dark_gray>────────────────────",
                    "<green>左键空手点中间格: <white>取出 1 组",
                    "<green>右键空手点中间格: <white>取出 1 个",
                    "<green>Shift+点击中间格: <white>直接取出至背包",
                    "<green>拿着物品点中间格: <white>存入（右键存 1 个）",
                    "<green>Shift+点击背包同类物品: <white>批量存入"
            )
    );

    public static final StorageUnitGuiSpec DEFAULT = new StorageUnitGuiSpec(DEFAULT_EMPTY, DEFAULT_FILLED, Map.of());

    public StorageUnitGuiSpec {
        if (emptyDisplayItem == null) emptyDisplayItem = DEFAULT_EMPTY;
        if (filledDisplayItem == null) filledDisplayItem = DEFAULT_FILLED;
        quickButtons = quickButtons != null ? Map.copyOf(quickButtons) : Map.of();
    }

    public record EmptyDisplaySpec(
            String material,
            String name,
            List<String> lore,
            boolean glow,
            boolean hideTooltip,
            @Nullable String itemModel,
            @Nullable Integer customModelData,
            @Nullable String head,
            @Nullable String color,
            List<String> itemFlags
    ) {
        public EmptyDisplaySpec {
            material = (material == null || material.isBlank()) ? "BLACK_STAINED_GLASS_PANE" : material.trim();
            if (name == null) name = DEFAULT_EMPTY.name();
            lore = lore != null ? List.copyOf(lore) : List.of();
            itemFlags = itemFlags != null ? List.copyOf(itemFlags) : List.of();
        }
    }

    public record FilledDisplaySpec(
            String name,
            List<String> lore
    ) {
        public FilledDisplaySpec {
            if (name == null) name = DEFAULT_FILLED.name();
            lore = lore != null ? List.copyOf(lore) : List.of();
        }
    }

    public record QuickButtonSpec(
            int slot,
            ButtonAction action,
            String material,
            String name,
            List<String> lore,
            boolean glow,
            boolean hideTooltip,
            @Nullable String itemModel,
            @Nullable Integer customModelData,
            @Nullable String head,
            @Nullable String color,
            List<String> itemFlags
    ) {
        public QuickButtonSpec {
            if (action == null) action = ButtonAction.NONE;
            material = (material == null || material.isBlank()) ? "CHEST" : material.trim();
            if (name == null) name = "";
            lore = lore != null ? List.copyOf(lore) : List.of();
            itemFlags = itemFlags != null ? List.copyOf(itemFlags) : List.of();
        }
    }
}
