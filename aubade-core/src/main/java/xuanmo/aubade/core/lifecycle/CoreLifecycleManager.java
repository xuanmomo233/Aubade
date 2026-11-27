package xuanmo.aubade.core.lifecycle;

import java.io.File;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.config.CoreConfig;
import xuanmo.aubade.core.features.blueprint.BlueprintGeneratorAddon;
import xuanmo.aubade.core.features.border.BorderAddon;
import xuanmo.aubade.core.island.IslandGrid;
import xuanmo.aubade.core.island.IslandManagerImpl;
import xuanmo.aubade.core.player.PlayerManagerImpl;
import xuanmo.aubade.core.storage.JdbcIslandRepository;
import xuanmo.aubade.core.storage.JdbcPlayerRepository;
import xuanmo.aubade.core.storage.StorageManager;
import xuanmo.aubade.core.ui.UiManager;

public class CoreLifecycleManager {

  private final AubadeCore core;
  private CoreConfig coreConfig;
  private StorageManager storageManager;
  private AddonLifecycleManager addonLifecycleManager;
  private IslandManagerImpl islandManager;
  private PlayerManagerImpl playerManager;
  private UiManager uiManager;
  private com.zaxxer.hikari.HikariDataSource standalonePool;

  public CoreLifecycleManager(AubadeCore core) {
    this.core = core;
  }

  public void onEnable() {
    if (core.getCoreConfig() == null) {
      this.coreConfig = new CoreConfig(new File(core.dataFolder(), "config.yml"), core.logger());
      this.coreConfig.load();
      core.coreConfig(coreConfig);
    } else {
      this.coreConfig = core.getCoreConfig();
    }

    var hostStorage = core.hostStorage();
    var configured = coreConfig.getStorageDescriptor();
    boolean shared = coreConfig.getRaw().getBoolean("storage.shared", false);
    if (shared && hostStorage == null) throw new IllegalStateException("独立版 Aubade 需要自己的数据源。");
    var descriptor =
        shared ? hostStorage.getDescriptor().withTablePrefix(configured.tablePrefix()) : configured;
    var source = hostStorage == null ? openPool(configured) : resolveSource(hostStorage, configured, shared);
    this.storageManager = new StorageManager(source, core.dataFolder(), descriptor, core.logger());
    storageManager.init();
    core.storageManager(storageManager);

    JdbcIslandRepository islandRepo =
        new JdbcIslandRepository(storageManager.getDataSource(), storageManager.prefix());
    IslandGrid grid = new IslandGrid();
    this.islandManager = new IslandManagerImpl(core, grid, islandRepo);
    core.islandManager(islandManager);
    if (core.getIslandSyncService() != null) {
      islandManager.setIslandSyncService(core.getIslandSyncService());
    }

    JdbcPlayerRepository playerRepo =
        new JdbcPlayerRepository(storageManager.getDataSource(), storageManager.prefix());
    this.playerManager = new PlayerManagerImpl(playerRepo);
    core.playerManager(playerManager);

    this.uiManager = new UiManager(core);
    core.uiManager(uiManager);

    this.addonLifecycleManager = new AddonLifecycleManager(core, storageManager);
    core.addonLifecycleManager(addonLifecycleManager);
    addonLifecycleManager.discoverGameModeAddons(core.getResourceLoader());
    var homeConfiguration = xuanmo.aubade.core.home.HomeConfiguration.load(coreConfig.getRaw());
    addonLifecycleManager.registerAddon(new BorderAddon(core));
    addonLifecycleManager.registerAddon(new BlueprintGeneratorAddon(core));
    addonLifecycleManager.enableAddons();
    var homes = new xuanmo.aubade.core.home.HomeService(core, homeConfiguration);
    core.homes(homes);
    islandManager.loadIndex();
    try {
      homes.start();
    } catch (java.io.IOException e) {
      throw new IllegalStateException("家园世界池启动失败", e);
    }
    new xuanmo.aubade.core.command.AubadeHomeCommands(core).registerHomeActions(core.getCommandManager());
  }

  public void onDisable() {
    try {
      core.closeOwnedResources();
      if (core.homes() != null) core.homes().close();
      if (addonLifecycleManager != null) addonLifecycleManager.disableAddons();
      if (storageManager != null) storageManager.shutdown();
      if (uiManager != null) uiManager.close();
    } finally {
      if (standalonePool != null) standalonePool.close();
    }
  }

  private javax.sql.DataSource openPool(xuanmo.arcartxsuite.api.storage.StorageDescriptor descriptor) {
    var pool = new com.zaxxer.hikari.HikariConfig();
    pool.setPoolName("Aubade");
    if (descriptor.isMysql()) {
      pool.setDriverClassName("com.mysql.cj.jdbc.Driver");
      pool.setJdbcUrl("jdbc:mysql://" + descriptor.host() + ":" + descriptor.port() + "/" + descriptor.database());
      pool.setUsername(descriptor.username());
      pool.setPassword(descriptor.password());
      pool.setMaximumPoolSize(Math.max(1, descriptor.poolSize()));
    } else {
      var folder = core.dataFolder().toPath().toAbsolutePath().normalize();
      var database = folder.resolve(descriptor.sqliteFileName()).normalize();
      if (!folder.equals(database.getParent())) throw new IllegalArgumentException("SQLite 文件需存放在 Aubade 数据目录下。");
      pool.setDriverClassName("org.sqlite.JDBC");
      pool.setJdbcUrl("jdbc:sqlite:" + database);
      pool.setMaximumPoolSize(1);
    }
    standalonePool = new com.zaxxer.hikari.HikariDataSource(pool);
    return standalonePool;
  }

  private javax.sql.DataSource resolveSource(
      xuanmo.arcartxsuite.api.storage.StorageManager host,
      xuanmo.arcartxsuite.api.storage.StorageDescriptor descriptor,
      boolean shared) {
    try {
      return host.resolveModuleDataSource(
          "aubade", descriptor.sqliteFileName(), core.dataFolder(), shared ? null : descriptor);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException("无法获取 Aubade 数据源", e);
    }
  }

  public void onReload() {
    CoreConfig next = new CoreConfig(new File(core.dataFolder(), "config.yml"), core.logger());
    next.load();
    if (core.hostStorage() == null) xuanmo.aubade.core.AubadePlugin.validateStandalone(next);
    if (!next.getStorageDescriptor().equals(coreConfig.getStorageDescriptor())
        || next.getRaw().getBoolean("storage.shared", false)
            != coreConfig.getRaw().getBoolean("storage.shared", false)
        || next.isSyncEnabled() != coreConfig.isSyncEnabled()
        || !next.getSyncChannel().equals(coreConfig.getSyncChannel()))
      throw new IllegalArgumentException("存储或跨服通道变更需要完整重载 Aubade 模块");
    if (core.homes() != null)
      core.homes().reload(xuanmo.aubade.core.home.HomeConfiguration.load(next.getRaw()));
    coreConfig = next;
    core.coreConfig(next);
    if (addonLifecycleManager != null) {
      addonLifecycleManager.reloadAddons();
    }
  }

  public CoreConfig getCoreConfig() {
    return coreConfig;
  }

  public StorageManager getStorageManager() {
    return storageManager;
  }

  public AddonLifecycleManager getAddonLifecycleManager() {
    return addonLifecycleManager;
  }

  public IslandManagerImpl getIslandManager() {
    return islandManager;
  }

  public PlayerManagerImpl getPlayerManager() {
    return playerManager;
  }

  public UiManager getUiManager() {
    return uiManager;
  }
}
