package com.aetherchests.util;

import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Paper-native binary ItemStack array serialization helper using {@link ItemStack#serializeItemsAsBytes}.
 */
public final class InventorySerializer {

    private InventorySerializer() {
    }

    public static byte[] serializePages(List<ItemStack[]> pages) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(pages.size());
            for (ItemStack[] contents : pages) {
                byte[] bytes = ItemStack.serializeItemsAsBytes(contents);
                out.writeInt(bytes.length);
                out.write(bytes);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to serialize chest pages", ex);
        }
        return baos.toByteArray();
    }

    public static List<ItemStack[]> deserializePages(byte[] data) {
        if (data == null || data.length == 0) {
            return List.of();
        }
        List<ItemStack[]> pages = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int len = in.readInt();
                byte[] pageBytes = in.readNBytes(len);
                pages.add(ItemStack.deserializeItemsFromBytes(pageBytes));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to deserialize chest pages", ex);
        }
        return pages;
    }
}
