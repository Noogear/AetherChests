package com.aether.chests.hook.craftengine;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.hook.ChestCarrierBridge;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import net.momirealms.craftengine.core.block.behavior.BlockBehaviors;
import net.momirealms.craftengine.core.plugin.compatibility.PluginTask;
import net.momirealms.craftengine.core.registry.BuiltInRegistries;
import net.momirealms.craftengine.core.util.Key;

/**
 * Isolated CraftEngine bootstrapper invoked reflectively only when CraftEngine is present.
 */
public final class CraftEngineHookBootstrap {

    public static final Key CHEST_BEHAVIOR_KEY = Key.of("aetherchests", "chest");

    private CraftEngineHookBootstrap() {
    }

    /**
     * Registers {@code aetherchests:chest} during {@code onLoad} before CraftEngine parses packs.
     */
    public static void registerOnLoad(AetherChestsPlugin plugin) {
        Runnable registerAction = () -> {
            if (!BuiltInRegistries.BLOCK_BEHAVIOR_TYPE.containsKey(CHEST_BEHAVIOR_KEY)) {
                BlockBehaviors.register(CHEST_BEHAVIOR_KEY, AetherChestBlockBehavior.FACTORY);
                plugin.getLogger().info("Registered CraftEngine custom BlockBehavior: " + CHEST_BEHAVIOR_KEY.asString());
            }
        };

        try {
            BukkitCraftEngine.instance().beforeEnableTaskRegistry()
                    .registerTask(PluginTask.create(registerAction, "AetherChests"));
        } catch (IllegalStateException notBootstrappedYet) {
            // Legacy loader fallback if CraftEngine initializes later in onLoad
            registerAction.run();
        }
    }

    public static ChestCarrierBridge createBridge(AetherChestsPlugin plugin) {
        return new CraftEngineHookImpl(plugin);
    }
}
