package com.aether.chests.platform;

import com.aether.chests.AetherChestsPlugin;
import org.bukkit.Bukkit;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Semantic Paper/Minecraft version router selecting the matching compiled NMS generation implementation
 * lazily via {@code Class.forName}, keeping higher-bytecode generations (e.g. Java 25 for 26.x)
 * unloaded on older server JVMs.
 */
public final class NmsPlatformLoader {

    private static final Pattern VERSION_PATTERN = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final String IMPL_PACKAGE_PREFIX = "com.aether.chests.nms.";
    private static final String IMPL_CLASS_SIMPLE = ".PlatformBridgeImpl";

    private NmsPlatformLoader() {
    }

    public record MinecraftVersion(int major, int minor, int patch) implements Comparable<MinecraftVersion> {

        @Override
        public int compareTo(MinecraftVersion other) {
            int cmp = Integer.compare(this.major, other.major);
            if (cmp != 0) {
                return cmp;
            }
            cmp = Integer.compare(this.minor, other.minor);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(this.patch, other.patch);
        }

        public static MinecraftVersion of(int major, int minor, int patch) {
            return new MinecraftVersion(major, minor, patch);
        }

        public static MinecraftVersion parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return of(1, 21, 4);
            }
            Matcher matcher = VERSION_PATTERN.matcher(raw);
            if (!matcher.find()) {
                return of(1, 21, 4);
            }
            int major = Integer.parseInt(matcher.group(1));
            int minor = Integer.parseInt(matcher.group(2));
            int patch = matcher.group(3) != null ? Integer.parseInt(matcher.group(3)) : 0;
            return of(major, minor, patch);
        }
    }

    /**
     * Resolves ordered candidate generation IDs for the given server Minecraft version string.
     * Exact generation comes first, followed by safe nearest-lower fallbacks within the same era.
     */
    public static List<String> resolveGenerationCandidates(String rawMinecraftVersion) {
        MinecraftVersion ver = MinecraftVersion.parse(rawMinecraftVersion);
        List<String> candidates = new ArrayList<>(3);

        // Year-based Paper versioning (26.1+) runs natively on Java 25+ without mappings obfuscation.
        if (ver.compareTo(MinecraftVersion.of(26, 3, 0)) >= 0) {
            candidates.add("v26_3");
            return candidates;
        }
        if (ver.major() >= 26) {
            candidates.add("v26_1");
            return candidates;
        }

        // Legacy 1.21.x generation mapping (Java 21).
        if (ver.compareTo(MinecraftVersion.of(1, 21, 9)) >= 0) {
            candidates.add("v1_21_9");
            candidates.add("v1_21_6");
            return candidates;
        }
        if (ver.compareTo(MinecraftVersion.of(1, 21, 6)) >= 0) {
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
