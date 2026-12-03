package com.aether.chests.hook.protection;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.config.MainConfig;
import com.aether.protection.ProbeMode;
import com.aether.protection.ProbePolicy;
import com.aether.protection.ProtectionConfig;
import com.aether.protection.CraftEngineAntiGriefProvider;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Region-safe unified protection adapter combining AetherLib's {@link CraftEngineAntiGriefProvider}
 * with {@link com.aether.protection.ProtectionService} Pre-Monitor probe engine.
 */
public final class ProtectionService {

    public static final String BYPASS_PROTECTION_PERMISSION = "aetherchests.bypass.protection";

    private final @Nullable AetherChestsPlugin plugin;
    private final @Nullable com.aether.protection.ProtectionService delegate;
    private final CraftEngineAntiGriefProvider craftEngineAntiGrief = new CraftEngineAntiGriefProvider();

    public ProtectionService(@Nullable AetherChestsPlugin plugin) {
        this.plugin = plugin;
        if (plugin != null) {
            this.delegate = new com.aether.protection.ProtectionService(plugin, plugin.getSLF4JLogger(), BYPASS_PROTECTION_PERMISSION);
            refreshConfig();
        } else {
            this.delegate = null;
        }
    }

    public void refreshConfig() {
        if (plugin == null || delegate == null || plugin.getPluginConfig() == null) {
            return;
        }
        MainConfig.HooksSettings hooks = plugin.getPluginConfig().hooks();
        ProtectionConfig cfg = new ProtectionConfig(
                !hooks.protectionEnabled(),
                ProbeMode.BREAK,
                ProbePolicy.ANY_ALLOW,
                java.util.List.of(),
                java.util.List.of(),
                true,
                30,
                false,
                hooks.excludedProtectionPlugins()
        );
        delegate.configure(cfg);
    }

    public boolean isProtectionEnabled() {
        return plugin == null
                || plugin.getPluginConfig() == null
                || plugin.getPluginConfig().hooks().protectionEnabled();
    }

    public boolean canOpenContainer(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        return canOpenContainer(player, block, face, true);
    }

    public boolean canOpenContainer(
            @Nullable Player player,
            @Nullable Block block,
            @Nullable BlockFace face,
            boolean probeFallbackWithAntiGrief
    ) {
        if (player == null || block == null) {
            return false;
        }
        if (plugin == null || delegate == null || Bukkit.getServer() == null || !isProtectionEnabled()) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        Location loc = block.getLocation();
        if (!isLocallyProbeable(loc)) {
            return false;
        }
        if (!craftEngineAntiGrief.testOpenContainer(player, loc)) {
            return false;
        }
        if (!probeFallbackWithAntiGrief && craftEngineAntiGrief.hasProviders()) {
            return true;
        }
        return delegate.canOpenContainer(player, block, face != null ? face : BlockFace.UP);
    }

    public boolean canPlaceFast(@Nullable Player player, @Nullable Location loc) {
        if (player == null || loc == null) {
            return false;
        }
        if (plugin == null || Bukkit.getServer() == null || !isProtectionEnabled()) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        return isLocallyProbeable(loc) && craftEngineAntiGrief.testPlace(player, loc);
    }

    public boolean canBreakBlock(@Nullable Player player, @Nullable Block block) {
        if (player == null || block == null) {
            return false;
        }
        if (plugin == null || delegate == null || Bukkit.getServer() == null || !isProtectionEnabled()) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        Location loc = block.getLocation();
        if (!isLocallyProbeable(loc)) {
            return false;
        }
        if (!craftEngineAntiGrief.testBreak(player, loc)) {
            return false;
        }
        if (craftEngineAntiGrief.hasProviders()) {
            return true;
        }
        return delegate.canBreak(player, block);
    }

    private static boolean isLocallyProbeable(Location loc) {
        return loc.getWorld() != null && loc.isChunkLoaded() && Bukkit.isOwnedByCurrentRegion(loc);
    }
}
