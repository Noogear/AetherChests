package com.aether.chests.platform;

import com.aether.chests.AetherChestsPlugin;
import com.aether.runtime.PaperRuntime;
import org.bukkit.Bukkit;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/**
 * Semantic Paper/Minecraft version router selecting the matching compiled NMS generation implementation
 * lazily via {@code Class.forName}, keeping higher-bytecode generations (e.g. Java 25 for 26.x)
 * unloaded on older server JVMs.
 */
public final class NmsPlatformLoader {

    private static final String IMPL_PACKAGE_PREFIX = "com.aether.chests.nms.";
    private static final String IMPL_CLASS_SIMPLE = ".PlatformBridgeImpl";

    private NmsPlatformLoader() {
    }

    /**
     * Resolves ordered candidate generation IDs for the given server Minecraft version string.
     * Exact generation comes first, followed by safe nearest-lower fallbacks within the same era.
     */
    public static List<String> resolveGenerationCandidates(String rawMinecraftVersion) {
        PaperRuntime.MinecraftVersion ver = PaperRuntime.MinecraftVersion.parse(rawMinecraftVersion);
        List<String> candidates = new ArrayList<>(3);

        // Year-based Paper versioning (26.1+) runs natively on Java 25+ without mappings obfuscation.
        if (ver.isAtLeast(26, 3, 0)) {
            candidates.add("v26_3");
            return candidates;
        }
        if (ver.major() >= 26) {
            candidates.add("v26_1");
            return candidates;
        }

        if (!ver.isAtLeast(1, 21, 4)) {
            throw new IllegalStateException("Unsupported Minecraft version " + rawMinecraftVersion
                    + ": AetherChests requires Paper/Folia 1.21.4 – 26.3.");
        }

        // 1.21.x generation mapping (Java 21).
        if (ver.isAtLeast(1, 21, 9)) {
            candidates.add("v1_21_9");
            candidates.add("v1_21_6");
            return candidates;
        }
        if (ver.isAtLeast(1, 21, 6)) {
            candidates.add("v1_21_6");
            candidates.add("v1_21_4");
            return candidates;
        }

        candidates.add("v1_21_4");
        return candidates;
    }

    public static NmsPlatformBridge load(AetherChestsPlugin plugin) {
        String rawVersion = Bukkit.getMinecraftVersion();
        List<String> candidates = resolveGenerationCandidates(rawVersion);
        Throwable lastFailure = null;

        for (String generationId : candidates) {
            String fqcn = IMPL_PACKAGE_PREFIX + generationId + IMPL_CLASS_SIMPLE;
            try {
                Class<?> implClass = Class.forName(fqcn);
                Constructor<?> ctor = implClass.getConstructor(AetherChestsPlugin.class);
                NmsPlatformBridge bridge = (NmsPlatformBridge) ctor.newInstance(plugin);
                plugin.getLogger().info("Loaded NMS bridge generation '" + bridge.nmsGenerationId()
                        + "' for Minecraft " + rawVersion + ".");
                return bridge;
            } catch (ClassNotFoundException ex) {
                lastFailure = ex;
            } catch (UnsupportedClassVersionError ex) {
                lastFailure = ex;
                plugin.getLogger().warning("Skipping NMS generation '" + generationId
                        + "' due to JVM class version mismatch: " + ex.getMessage());
            } catch (Throwable ex) {
                lastFailure = ex;
                plugin.getLogger().warning("Failed initializing NMS generation '" + generationId
                        + "' for Minecraft " + rawVersion + ": " + ex.getMessage());
            }
        }

        throw new IllegalStateException(
                "No compatible NMS generation found for Minecraft " + rawVersion
                        + " (tried " + candidates + ")",
                lastFailure
        );
    }
}
