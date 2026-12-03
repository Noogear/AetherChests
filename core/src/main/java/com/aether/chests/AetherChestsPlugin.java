package com.aether.chests;

import com.aether.chests.api.AetherChestsAPI;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.hook.StackerProvider;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.sell.EconomyDepositProvider;
import com.aether.chests.api.sell.PriceProvider;
import com.aether.item.CustomItemRegistry;
import com.aether.command.AetherCommandRegistrar;
import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.hook.DeferredPluginHook;
import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.chests.chest.ChestManager;
import com.aether.chests.command.AetherCommands;
import com.aether.chests.config.MainConfig;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.hook.ChestCarrierBridge;
import com.aether.chests.hook.protection.ProtectionService;
import com.aether.chests.listener.BlockListener;
import com.aether.chests.listener.ChunkListener;
import com.aether.chests.listener.InventoryListener;
import com.aether.chests.listener.LinkedChestListener;
import com.aether.chests.platform.NmsPlatformBridge;
import com.aether.chests.platform.NmsPlatformLoader;
import com.aether.chests.service.AutoSellService;
import com.aether.chests.service.HologramService;
import com.aether.chests.service.ParticleService;
import com.aether.chests.service.SellNotifierService;
import com.aether.chests.service.SuctionService;
import com.aether.chests.storage.DatabaseService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;

/**
 * Main entry point for AetherChests targeting Paper & Folia 1.21.4+.
 */
public final class AetherChestsPlugin extends JavaPlugin implements AetherChestsAPI.Provider {

    private static final StackerProvider DEFAULT_STACKER = new StackerProvider() {};
    private static final StackerProvider ROSE_STACKER_PROVIDER = new StackerProvider() {
        @Override
        public int getItemAmount(Item item) {
            return RoseStackerBridge.getItemAmount(item);
        }

        @Override
        public void setItemAmount(Item item, int amount) {
            RoseStackerBridge.setItemAmount(item, amount);
        }

        @Override
        public void removeItem(Item item) {
            RoseStackerBridge.removeItem(item);
        }
    };

    private AetherScheduler scheduler;
    private MessageBundle messageService;
    private PluginConfig pluginConfig;
    private DatabaseService databaseService;
    private NmsPlatformBridge nmsBridge;
    private ParticleService particleService;
    private SuctionService suctionService;
    private SellNotifierService sellNotifierService;
    private AutoSellService autoSellService;
    private ChestManager chestManager;
    private ProtectionService protectionService;
    private HologramService hologramService;

    private volatile ChestCarrierBridge carrierBridge = ChestCarrierBridge.NOOP;
    private volatile StackerProvider stackerProvider = DEFAULT_STACKER;
    private volatile boolean externalStackerOverride = false;
    private boolean craftEngineEnabledOnLoad = false;
    private boolean initialized = false;

    @Override
    public void onLoad() {
        if (!PluginConfig.isCraftEngineEnabled(this)) {
            this.craftEngineEnabledOnLoad = false;
            getLogger().info("CraftEngine integration is disabled in config.yml (craftengine.enabled=false); skipping aetherchests:chest registration.");
            return;
        }
        try {
            Class.forName("net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine");
            Class<?> bootstrap = Class.forName("com.aether.chests.hook.craftengine.CraftEngineHookBootstrap");
            bootstrap.getMethod("registerOnLoad", AetherChestsPlugin.class).invoke(null, this);
            this.craftEngineEnabledOnLoad = true;
        } catch (ClassNotFoundException ignored) {
            // CraftEngine is optional; continue safely without it.
        } catch (Throwable ex) {
            getLogger().warning("Failed to hook CraftEngine during onLoad: " + ex.getMessage());
        }
    }

    @Override
    public void onEnable() {
        this.scheduler = new AetherScheduler(this);
        ConfigManager configManager = PluginConfig.createConfigManager();
        this.messageService = MessageBundle.loadDefault(
                configManager,
                getDataFolder().toPath(),
                PaperDiagnostics.resourceProvider(this),
                "zh_CN",
                "lang/zh_CN.yml",
                "lang/en_US.yml"
        );
        PaperDiagnostics.flush(messageService.diagnostics(), getComponentLogger());
        this.pluginConfig = new PluginConfig(configManager, this, messageService);
        this.messageService.setDefaultLocale(Locale.forLanguageTag(AetherDataLayout.normalizeLocale(pluginConfig.main().locale()).replace('_', '-')));
        this.databaseService = new DatabaseService(this, pluginConfig);
        this.nmsBridge = NmsPlatformLoader.load(this);
        this.particleService = new ParticleService();
        this.suctionService = new SuctionService(this);
        this.sellNotifierService = new SellNotifierService(this);
        this.autoSellService = new AutoSellService(this);
        this.chestManager = new ChestManager(this, databaseService);
        this.protectionService = new ProtectionService(this);
        this.hologramService = new HologramService(this);

        try {
            databaseService.initialize();
        } catch (Exception ex) {
            getLogger().severe("Failed to initialize database, disabling AetherChests: " + ex.getMessage());
            ex.printStackTrace();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        boolean cePluginEnabled = Bukkit.getPluginManager().isPluginEnabled("CraftEngine");
        if (pluginConfig.craftEngine().enabled() && cePluginEnabled) {
            if (!craftEngineEnabledOnLoad) {
                getLogger().warning("craftengine.enabled=true in config.yml was enabled after onLoad; restart the server to register aetherchests:chest.");
            } else {
                try {
                    Class<?> bootstrap = Class.forName("com.aether.chests.hook.craftengine.CraftEngineHookBootstrap");
                    this.carrierBridge = (ChestCarrierBridge) bootstrap
                            .getMethod("createBridge", AetherChestsPlugin.class)
                            .invoke(null, this);
                } catch (Throwable ex) {
                    getLogger().warning("Failed to initialize CraftEngine bridge: " + ex.getMessage());
                    this.carrierBridge = ChestCarrierBridge.NOOP;
                }
            }
        } else if (!pluginConfig.craftEngine().enabled() && cePluginEnabled) {
            getLogger().info("CraftEngine is installed, but AetherChests CraftEngine hook is disabled in config.yml.");
        }

        refreshConfiguredStackerProvider();

        AetherChestsAPI.registerProvider(this);
        ItemMatcher.setCustomItemPredicate(CustomItemRegistry::matches);

        PluginManager pm = Bukkit.getPluginManager();
        pm.registerEvents(new BlockListener(this), this);
        pm.registerEvents(new ChunkListener(chestManager), this);
        pm.registerEvents(new InventoryListener(this), this);
        pm.registerEvents(new LinkedChestListener(this), this);

        AetherCommandRegistrar commandRegistrar = new AetherCommandRegistrar();
        new AetherCommands(this).register(commandRegistrar);
        commandRegistrar.attachToLifecycle(this);

        carrierBridge.onAetherChestsEnable();
        chestManager.loadInitialData();
        chestManager.startAutoSaveTask();
        sellNotifierService.start();
        hologramService.start();
        DeferredPluginHook.whenEnabled(this, "RoseStacker", () -> {
            if (initialized && !externalStackerOverride && stackerProvider == DEFAULT_STACKER) {
                refreshConfiguredStackerProvider();
            }
        });
        DeferredPluginHook.whenEnabled(this, "packetevents", () -> {
            if (initialized && !hologramService.isBridgeAvailable()) {
                hologramService.reload();
            }
        });
        initialized = true;
        boolean roseStackerHooked = stackerProvider == ROSE_STACKER_PROVIDER;
        getLogger().info("AetherChests enabled successfully (Paper/Folia 1.21.4+"
                + (carrierBridge.isAvailable() ? ", CraftEngine hooked" : "")
                + (roseStackerHooked ? ", RoseStacker hooked" : "")
                + (hologramService.isBridgeAvailable() ? ", PacketEvents hooked" : "") + ").");
    }

    public void refreshConfiguredStackerProvider() {
        if (externalStackerOverride) {
            return;
        }
        MainConfig.StackerProviderType type = pluginConfig.settings().stackerProvider();
        if (type == MainConfig.StackerProviderType.DEFAULT) {
            this.stackerProvider = DEFAULT_STACKER;
            return;
        }
        if (RoseStackerBridge.isAvailable()) {
            this.stackerProvider = ROSE_STACKER_PROVIDER;
            getLogger().info("Hooked RoseStacker for stacked item suction and drops.");
            return;
        } else if (type == MainConfig.StackerProviderType.ROSESTACKER) {
            getLogger().warning("stacker-provider=ROSESTACKER is configured, but RoseStacker is not enabled; falling back to DEFAULT.");
        }
        this.stackerProvider = DEFAULT_STACKER;
    }

    @Override
    public void onDisable() {
        if (!initialized) {
            return;
        }
        ItemMatcher.setCustomItemPredicate(null);
        AetherChestsAPI.unregisterProvider();
        DeferredPluginHook.detachAll(this);
        sellNotifierService.stop();
        autoSellService.close();
        hologramService.shutdown();
        carrierBridge.onAetherChestsDisable();
        chestManager.shutdownFlushBlocking();
        scheduler.close();
        getLogger().info("AetherChests disabled cleanly.");
    }

    public AetherScheduler getScheduler() {
        return scheduler;
    }

    public ChestCarrierBridge getCarrierBridge() {
        return carrierBridge;
    }

    public MessageBundle getMessageService() {
        return messageService;
    }

    public PluginConfig getPluginConfig() {
        return pluginConfig;
    }

    /**
     * Plays a configured open/close sound if set; returns {@code false} to let vanilla sound play.
     */
    public boolean playConfiguredChestSound(boolean opening, org.bukkit.World world, double x, double y, double z) {
        if (pluginConfig == null || world == null) {
            return false;
        }
        var sound = opening ? pluginConfig.sounds().chestOpen() : pluginConfig.sounds().chestClose();
        if (sound.isSilent()) {
            return false;
        }
        sound.playAt(world, x, y, z);
        return true;
    }

    public NmsPlatformBridge getNmsBridge() {
        return nmsBridge;
    }

    public ParticleService getParticleService() {
        return particleService;
    }

    public SuctionService getSuctionService() {
        return suctionService;
    }

    public AutoSellService getAutoSellService() {
        return autoSellService;
    }

    public SellNotifierService getSellNotifierService() {
        return sellNotifierService;
    }

    public ChestManager getChestManager() {
        return chestManager;
    }

    public ProtectionService getProtectionService() {
        return protectionService;
    }

    public HologramService getHologramService() {
        return hologramService;
    }

    @Override
    public @Nullable AetherChest getChest(Location location) {
        return chestManager.getChest(location);
    }

    @Override
    public @Nullable ChestProfile getChestProfile(String id) {
        return pluginConfig.profile(id);
    }

    @Override
    public @Nullable ChestProfile getChestProfile(ItemStack itemStack) {
        return chestManager.resolveProfileFromItem(itemStack);
    }

    @Override
    public Collection<ChestProfile> getAllChestProfiles() {
        return pluginConfig.allProfiles();
    }

    @Override
    public void setPriceProvider(PriceProvider priceProvider) {
        autoSellService.setPriceProvider(Objects.requireNonNull(priceProvider, "priceProvider"));
    }

    @Override
    public PriceProvider getPriceProvider() {
        return autoSellService.getPriceProvider();
    }

    @Override
    public void setEconomyDepositProvider(EconomyDepositProvider depositProvider) {
        autoSellService.setDepositProvider(Objects.requireNonNull(depositProvider, "depositProvider"));
    }

    @Override
    public EconomyDepositProvider getEconomyDepositProvider() {
        return autoSellService.getDepositProvider();
    }

    @Override
    public void setStackerProvider(StackerProvider stackerProvider) {
        this.stackerProvider = Objects.requireNonNull(stackerProvider, "stackerProvider");
        this.externalStackerOverride = true;
    }

    @Override
    public StackerProvider getStackerProvider() {
        return stackerProvider;
    }

    public boolean isDefaultStackerProvider() {
        return stackerProvider == DEFAULT_STACKER;
    }
}
