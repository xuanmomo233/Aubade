package xuanmo.aubade.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;
import xuanmo.arcartxsuite.api.bridge.ItemBridgeAPI;
import xuanmo.arcartxsuite.api.bridge.PacketBridgeAPI;
import xuanmo.arcartxsuite.api.currency.CurrencyBridgeAPI;
import xuanmo.arcartxsuite.api.item.ItemSourceRegistry;
import xuanmo.aubade.core.command.AubadeCommandRouter;
import xuanmo.aubade.core.config.CoreConfig;
import xuanmo.aubade.core.island.IslandManagerImpl;
import xuanmo.aubade.core.lifecycle.AddonLifecycleManager;
import xuanmo.aubade.core.lifecycle.CoreLifecycleManager;
import xuanmo.aubade.core.player.PlayerManagerImpl;
import xuanmo.aubade.core.storage.StorageManager;
import xuanmo.aubade.core.sync.IslandSyncService;
import xuanmo.aubade.core.ui.UiManager;

public final class AubadeCore {

  private static AubadeCore instance;

  private final JavaPlugin plugin;
  private final Logger logger;
  private final File dataFolder;
  private final ClassLoader resourceLoader;
  private final @Nullable PacketBridgeAPI packetBridge;
  private final @Nullable CurrencyBridgeAPI currencyManager;
  private final @Nullable ItemBridgeAPI itemStackBridge;
  private final @Nullable ItemSourceRegistry itemSourceRegistry;

  private CoreLifecycleManager lifecycleManager;
  private CoreConfig coreConfig;
  private StorageManager storageManager;
  private AddonLifecycleManager addonLifecycleManager;
  private AubadeCommandRouter commandManager;
  private IslandManagerImpl islandManager;
  private PlayerManagerImpl playerManager;
  private UiManager uiManager;
  private xuanmo.arcartxsuite.api.storage.StorageManager hostStorage;
  private xuanmo.aubade.core.home.HomeService homes;
  private final java.util.List<org.bukkit.event.Listener> ownedListeners =
      new java.util.ArrayList<>();
  private final java.util.List<org.bukkit.scheduler.BukkitTask> ownedTasks =
      new java.util.ArrayList<>();
  private final java.util.List<java.util.concurrent.CompletableFuture<?>> ownedFutures =
      new java.util.ArrayList<>();
  private volatile boolean stopping;
  private @Nullable IslandSyncService islandSyncService;

  public AubadeCore(
      JavaPlugin plugin,
      File dataFolder,
      ClassLoader resourceLoader,
      @Nullable PacketBridgeAPI packetBridge,
      @Nullable CurrencyBridgeAPI currencyManager,
      @Nullable ItemBridgeAPI itemStackBridge,
      @Nullable ItemSourceRegistry itemSourceRegistry) {
    this.plugin = plugin;
    this.logger = plugin.getLogger();
    this.dataFolder = dataFolder;
    this.resourceLoader = resourceLoader;
    this.packetBridge = packetBridge;
    this.currencyManager = currencyManager;
    this.itemStackBridge = itemStackBridge;
    this.itemSourceRegistry = itemSourceRegistry;
  }

  public static AubadeCore get() {
    if (instance == null) {
      throw new IllegalStateException("AubadeCore 尚未初始化");
    }
    return instance;
  }

  public static void set(@Nullable AubadeCore core) {
    instance = core;
  }

  public JavaPlugin plugin() {
    return plugin;
  }

  public void hostStorage(xuanmo.arcartxsuite.api.storage.StorageManager storage) {
    this.hostStorage = storage;
  }

  public xuanmo.arcartxsuite.api.storage.StorageManager hostStorage() {
    return hostStorage;
  }

  public xuanmo.aubade.core.home.HomeService homes() {
    return homes;
  }

  public void homes(xuanmo.aubade.core.home.HomeService service) {
    homes = service;
  }

  public boolean stopping() {
    return stopping;
  }

  public void registerListener(org.bukkit.event.Listener listener) {
    ownedListeners.add(listener);
    getServer().getPluginManager().registerEvents(listener, plugin);
  }

  public org.bukkit.scheduler.BukkitTask repeat(Runnable action, long delay, long period) {
    var task =
        getServer()
            .getScheduler()
            .runTaskTimer(
                plugin,
                () -> {
                  if (!stopping) action.run();
                },
                delay,
                period);
    ownedTasks.add(task);
    return task;
  }

  public void closeOwnedResources() {
    stopping = true;
    ownedTasks.forEach(org.bukkit.scheduler.BukkitTask::cancel);
    ownedTasks.clear();
    ownedFutures.forEach(
        future ->
            future.completeExceptionally(
                new java.util.concurrent.CancellationException("Aubade 已关闭")));
    ownedFutures.clear();
    ownedListeners.forEach(org.bukkit.event.HandlerList::unregisterAll);
    ownedListeners.clear();
  }

  public org.bukkit.scheduler.BukkitTask ownTask(
      org.bukkit.scheduler.BukkitTask task, java.util.concurrent.CompletableFuture<?> future) {
    ownedFutures.removeIf(java.util.concurrent.CompletableFuture::isDone);
    ownedTasks.removeIf(org.bukkit.scheduler.BukkitTask::isCancelled);
    ownedTasks.add(task);
    ownedFutures.add(future);
    return task;
  }

  public <T> java.util.concurrent.CompletableFuture<T> onMain(
      java.util.function.Supplier<T> action) {
    var result = new java.util.concurrent.CompletableFuture<T>();
    Runnable task =
        () -> {
          if (stopping) {
            result.completeExceptionally(
                new java.util.concurrent.CancellationException("Aubade 已关闭"));
            return;
          }
          try {
            result.complete(action.get());
          } catch (Exception e) {
            result.completeExceptionally(e);
          }
        };
    if (org.bukkit.Bukkit.isPrimaryThread()) task.run();
    else
      try {
        getServer().getScheduler().runTask(plugin, task);
      } catch (Exception e) {
        result.completeExceptionally(e);
      }
    return result;
  }

  public Logger logger() {
    return logger;
  }

  public File dataFolder() {
    return dataFolder;
  }

  public @Nullable PacketBridgeAPI packetBridge() {
    return packetBridge;
  }

  public @Nullable CurrencyBridgeAPI currencyManager() {
    return currencyManager;
  }

  public @Nullable ItemBridgeAPI itemStackBridge() {
    return itemStackBridge;
  }

  public @Nullable ItemSourceRegistry itemSourceRegistry() {
    return itemSourceRegistry;
  }

  public CoreLifecycleManager lifecycleManager() {
    return lifecycleManager;
  }

  public void lifecycleManager(CoreLifecycleManager lifecycleManager) {
    this.lifecycleManager = lifecycleManager;
  }

  public CoreConfig coreConfig() {
    return coreConfig;
  }

  public void coreConfig(CoreConfig coreConfig) {
    this.coreConfig = coreConfig;
  }

  public StorageManager storageManager() {
    return storageManager;
  }

  public void storageManager(StorageManager storageManager) {
    this.storageManager = storageManager;
  }

  public AddonLifecycleManager addonLifecycleManager() {
    return addonLifecycleManager;
  }

  public void addonLifecycleManager(AddonLifecycleManager addonLifecycleManager) {
    this.addonLifecycleManager = addonLifecycleManager;
  }

  public AubadeCommandRouter commandManager() {
    return commandManager;
  }

  public void commandManager(AubadeCommandRouter commandManager) {
    this.commandManager = commandManager;
  }

  public IslandManagerImpl islandManager() {
    return islandManager;
  }

  public void islandManager(IslandManagerImpl islandManager) {
    this.islandManager = islandManager;
  }

  public PlayerManagerImpl playerManager() {
    return playerManager;
  }

  public void playerManager(PlayerManagerImpl playerManager) {
    this.playerManager = playerManager;
  }

  public UiManager uiManager() {
    return uiManager;
  }

  public void uiManager(UiManager uiManager) {
    this.uiManager = uiManager;
  }

  public IslandSyncService islandSyncService() {
    return islandSyncService;
  }

  public void islandSyncService(@Nullable IslandSyncService islandSyncService) {
    this.islandSyncService = islandSyncService;
  }

  public @Nullable IslandSyncService getIslandSyncService() {
    return islandSyncService();
  }

  public Logger getLogger() {
    return logger();
  }

  public File getDataFolder() {
    return dataFolder();
  }

  public ClassLoader getResourceLoader() {
    return resourceLoader;
  }

  public Server getServer() {
    return plugin.getServer();
  }

  public void saveResource(String resourcePath, boolean replace) {
    File target = new File(dataFolder, resourcePath);
    if (target.exists() && !replace) {
      return;
    }
    if (target.getParentFile() != null && !target.getParentFile().exists()) {
      target.getParentFile().mkdirs();
    }
    try (InputStream input = resourceLoader.getResourceAsStream(resourcePath)) {
      if (input == null) {
        throw new IllegalArgumentException("Resource not found: " + resourcePath);
      }
      try (FileOutputStream output = new FileOutputStream(target)) {
        input.transferTo(output);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to save resource " + resourcePath, e);
    }
  }

  public CoreLifecycleManager getLifecycleManager() {
    return lifecycleManager();
  }

  public CoreConfig getCoreConfig() {
    return coreConfig();
  }

  public StorageManager getStorageManager() {
    return storageManager();
  }

  public AddonLifecycleManager getAddonLifecycleManager() {
    return addonLifecycleManager();
  }

  public AubadeCommandRouter getCommandManager() {
    return commandManager();
  }

  public IslandManagerImpl getIslandManager() {
    return islandManager();
  }

  public PlayerManagerImpl getPlayerManager() {
    return playerManager();
  }

  public UiManager getUiManager() {
    return uiManager();
  }
}
