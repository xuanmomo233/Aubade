package xuanmo.aubade.core.home;

import static org.junit.jupiter.api.Assertions.*;

import be.seeseemelk.mockbukkit.*;
import java.nio.file.*;
import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.PlayerMoveEvent;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.arcartxsuite.api.storage.StorageDescriptor;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.config.CoreConfig;
import xuanmo.aubade.core.island.*;
import xuanmo.aubade.core.storage.*;

class HomeTravelMockBukkitTest {
  @TempDir Path directory;
  ServerMock server;
  AubadeCore core;
  HomeService homes;
  JdbcIslandRepository repository;
  boolean closed;

  @BeforeEach
  void setup() throws Exception {
    server = MockBukkit.mock();
    var plugin = MockBukkit.createMockPlugin();
    server.addSimpleWorld("world");
    core =
        new AubadeCore(
            plugin, directory.toFile(), getClass().getClassLoader(), null, null, null, null);
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.set("island.create-price", 0);
    yaml.save(directory.resolve("config.yml").toFile());
    CoreConfig config =
        new CoreConfig(directory.resolve("config.yml").toFile(), plugin.getLogger());
    config.load();
    core.coreConfig(config);
    SQLiteDataSource source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("test.db"));
    try (Connection conn = source.getConnection()) {
      StorageManager.initializeSchema(conn, "aubade_");
    }
    var storage =
        new StorageManager(
            source, directory.toFile(), StorageDescriptor.sqlite("test.db"), plugin.getLogger());
    core.storageManager(storage);
    repository = new JdbcIslandRepository(source);
    core.islandManager(new IslandManagerImpl(core, new IslandGrid(), repository));
    homes = new HomeService(core, HomeConfiguration.load(yaml), directory.resolve("worlds"));
    core.homes(homes);
    homes.start();
  }

  @AfterEach
  void teardown() {
    try {
      if (core != null) core.closeOwnedResources();
      if (!closed && homes != null) homes.close();
    } finally {
      MockBukkit.unmock();
    }
  }

  private Island home(UUID owner, boolean locked) {
    Island island =
        new StoredIsland(
            UUID.randomUUID(),
            owner,
            new Location(null, 0, 64, 0),
            96,
            336,
            null,
            null,
            "skyblock",
            "",
            1);
    island.setName("家园");
    island.setDescription("");
    island.setLocked(locked);
    island.getMeta().put("home.backend", "pool");
    repository.save(island);
    return island;
  }

  private void waitFor(CompletableFuture<?> future) throws Exception {
    long deadline = System.nanoTime() + 2_000_000_000L;
    while (!future.isDone() && System.nanoTime() < deadline) {
      server.getScheduler().performOneTick();
      Thread.sleep(5);
    }
    assertTrue(future.isDone(), "异步传送未完成");
  }

  private void finishOperations() throws Exception {
    long deadline = System.nanoTime() + 3_000_000_000L;
    while (homes.pendingOperations() != 0 && System.nanoTime() < deadline) {
      server.getScheduler().performOneTick();
      Thread.sleep(5);
    }
    assertEquals(0, homes.pendingOperations(), "家园后台操作未完成");
  }

  @Test
  void unicodeTemplatesRemainSelectableAndMissingWorldEditFailsBeforeWorldWrites()
      throws Exception {
    Path templates = directory.resolve("templates");
    Files.createDirectories(templates);
    Files.write(templates.resolve("中文房屋.schem"), new byte[] {1});
    assertTrue(homes.templates().list().contains("中文房屋"));
    assertFalse(homes.templates().available("中文房屋"));
    assertThrows(IllegalStateException.class, () -> homes.templates().paste("中文房屋", null, null));
    assertEquals(0, homes.pool().loadedCount());
  }

  @Test
  void unusedPoolCanAdoptNewGeometryAfterReload() throws Exception {
    homes.close();
    core.closeOwnedResources();
    var yaml = new YamlConfiguration();
    yaml.set("world.pool.slot-size", 2048);
    var replacement =
        new xuanmo.aubade.core.world.pool.IslandPool(
            core, HomeConfiguration.load(yaml), directory.resolve("worlds"));
    try {
      assertDoesNotThrow(replacement::start);
    } finally {
      replacement.close();
    }
  }

  @Test
  void existingArchivePreventsGeometryChangeEvenBeforeFirstVisit() throws Exception {
    var island = home(UUID.randomUUID(), true);
    Path proof = directory.resolve("proof-world/region");
    Files.createDirectories(proof);
    Files.write(proof.resolve("r.2.2.mca"), new byte[8192]);
    homes.pool().archives().archive(island.getUniqueId(), proof.getParent(), 0);
    homes.close();
    core.closeOwnedResources();
    var yaml = new YamlConfiguration();
    yaml.set("world.pool.slot-size", 2048);
    var replacement =
        new xuanmo.aubade.core.world.pool.IslandPool(
            core, HomeConfiguration.load(yaml), directory.resolve("worlds"));
    try {
      assertThrows(java.io.IOException.class, replacement::start);
    } finally {
      replacement.close();
    }
    assertTrue(homes.pool().archives().exists(island.getUniqueId()));
  }

  @Test
  void crossServerStartupClaimsOnlyHomesWithLocalCompleteArchives() throws Exception {
    Island local = home(UUID.randomUUID(), true), unproven = home(UUID.randomUUID(), true);
    Path proof = directory.resolve("proof-world/region");
    Files.createDirectories(proof);
    Files.write(proof.resolve("r.2.2.mca"), new byte[8192]);
    homes.pool().archives().archive(local.getUniqueId(), proof.getParent(), 0);
    var source = core.getStorageManager().getDataSource();
    var plugin = core.plugin();
    homes.close();
    core.closeOwnedResources();
    CoreConfig config = core.getCoreConfig();
    config.getRaw().set("island.cross-server.enabled", true);
    config.getRaw().set("island.cross-server.server-name", "home-1");
    config.save();
    config.load();
    core =
        new AubadeCore(
            plugin, directory.toFile(), getClass().getClassLoader(), null, null, null, null);
    core.coreConfig(config);
    core.storageManager(
        new StorageManager(
            source,
            directory.toFile(),
            StorageDescriptor.mysql("localhost", 3306, "test", "test", "", 1, "aubade_"),
            plugin.getLogger()));
    core.islandManager(new IslandManagerImpl(core, new IslandGrid(), repository));
    core.getIslandManager().loadIndex();
    homes =
        new HomeService(core, HomeConfiguration.load(config.getRaw()), directory.resolve("worlds"));
    core.homes(homes);
    homes.start();
    finishOperations();
    assertEquals(
        "home-1",
        repository.findById(local.getUniqueId()).orElseThrow().getMeta().get("home.server"));
    assertTrue(
        repository
            .findById(unproven.getUniqueId())
            .orElseThrow()
            .getMeta()
            .getOrDefault("home.server", "")
            .isBlank());
  }

  @Test
  void secondPoolCannotTouchTheSameJournalWhileFirstIsActive() throws Exception {
    var second =
        new xuanmo.aubade.core.world.pool.IslandPool(
            core, homes.config(), directory.resolve("worlds"));
    try {
      assertThrows(java.io.IOException.class, second::start);
    } finally {
      second.close();
    }
  }

  @Test
  void movingCancelsWarmupBeforeAnyWorldLoads() {
    var player = server.addPlayer();
    player.addAttachment(core.plugin(), "aubade.player", true);
    Island island = home(player.getUniqueId(), true);
    Location from = player.getLocation(), to = from.clone().add(1, 0, 0);
    var result = homes.go(player, island, false);
    server.getPluginManager().callEvent(new PlayerMoveEvent(player, from, to));
    assertTrue(result.isDone());
    assertFalse(result.join());
    assertEquals(0, homes.pool().loadedCount());
  }

  @Test
  void accessRevokedDuringWarmupIsRecheckedBeforeLoading() throws Exception {
    var visitor = server.addPlayer();
    visitor.addAttachment(core.plugin(), "aubade.player", true);
    Island island = home(UUID.randomUUID(), false);
    var result = homes.go(visitor, island, false);
    island.setLocked(true);
    repository.save(island);
    server.getScheduler().performTicks(61);
    waitFor(result);
    assertFalse(result.join());
    assertEquals(0, homes.pool().loadedCount());
  }

  @Test
  void moduleCloseCancelsPendingWarmups() {
    var player = server.addPlayer();
    player.addAttachment(core.plugin(), "aubade.player", true);
    var result = homes.go(player, home(player.getUniqueId(), true), false);
    homes.close();
    closed = true;
    assertTrue(result.isDone());
    assertFalse(result.join());
    assertEquals(0, homes.pool().loadedCount());
  }
}
