package xuanmo.aubade.core.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.bukkit.Location;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import xuanmo.arcartxsuite.api.aubade.island.*;
import xuanmo.arcartxsuite.api.aubade.player.SkyPlayer;
import xuanmo.aubade.core.island.StoredIsland;

class JdbcIslandRepositoryTest {
  @TempDir Path directory;
  SQLiteDataSource source;
  JdbcIslandRepository repository;

  @BeforeEach
  void setUp() throws Exception {
    source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("data.db"));
    try (Connection conn = source.getConnection()) {
      StorageManager.initializeSchema(conn, "test_");
    }
    repository = new JdbcIslandRepository(source, "test_");
  }

  private Island island(UUID owner) {
    Island island =
        new StoredIsland(
            UUID.randomUUID(),
            owner,
            new Location(null, 1536.5, 64, 1536.25, 30, 5),
            96,
            336,
            null,
            null,
            "skyblock",
            "aubade_home_7",
            1234);
    island.setName("中文家园");
    island.setDescription("持久化验收");
    island.getMembers().put(owner, new IslandMember(owner, Role.OWNER));
    return island;
  }

  @Test
  void completeStateSurvivesNewRepositoryAndUnloadedWorld() {
    Island original = island(UUID.randomUUID());
    UUID operator = UUID.randomUUID(), banned = UUID.randomUUID(), trusted = UUID.randomUUID();
    original.getMembers().put(operator, new IslandMember(operator, Role.SUB_OWNER));
    original.getBannedPlayers().add(banned);
    original.getTrustedPlayers().add(trusted);
    original.getFlags().put("pvp", false);
    original.getMeta().put("home.backend", "pool");
    original.getMeta().put("warps.v2", "{\"含,引号\\\"\":\"值\"}");
    original.setLastLoginTime(5678);
    original.setLocked(true);
    repository.save(original);
    Island restored =
        new JdbcIslandRepository(source, "test_").findByOwner(original.getOwner()).orElseThrow();
    assertNull(restored.getWorld());
    assertEquals("aubade_home_7", StoredIsland.worldName(restored));
    assertEquals("skyblock", StoredIsland.modeId(restored));
    assertEquals(1234, restored.getCreatedTime());
    assertEquals(5678, restored.getLastLoginTime());
    assertEquals(original.getMeta(), restored.getMeta());
    assertEquals(original.getFlags(), restored.getFlags());
    assertEquals(Role.SUB_OWNER, restored.getMembers().get(operator).getRole());
    assertEquals(Set.of(banned), restored.getBannedPlayers());
    assertEquals(Set.of(trusted), restored.getTrustedPlayers());
    assertEquals(1536.5, restored.getCenter().getX());
    assertEquals(30, restored.getCenter().getYaw());
    assertTrue(restored.isLocked());
    repository.save(restored);
    assertEquals(1234, repository.findById(original.getUniqueId()).orElseThrow().getCreatedTime());
  }

  @Test
  void failedMemberWriteRollsBackBothIslandAndAccessLists() {
    Island original = island(UUID.randomUUID());
    repository.save(original);
    Island broken = JdbcIslandRepository.snapshot(original);
    broken.setName("不应保存");
    broken.getMembers().put(UUID.randomUUID(), new IslandMember(UUID.randomUUID(), null));
    assertThrows(StorageException.class, () -> repository.save(broken));
    Island restored = repository.findById(original.getUniqueId()).orElseThrow();
    assertEquals(original.getName(), restored.getName());
    assertEquals(1, restored.getMembers().size());
  }

  @Test
  void duplicateOwnerCannotCreateTwoHomes() {
    UUID owner = UUID.randomUUID();
    Island first = island(owner);
    repository.save(first);
    assertThrows(StorageException.class, () -> repository.save(island(owner)));
    assertEquals(first.getUniqueId(), repository.findByOwner(owner).orElseThrow().getUniqueId());
    assertEquals(1, repository.findAll().size());
  }

  @Test
  void staleSnapshotCannotOverwriteAConcurrentAccessChange() {
    Island original = island(UUID.randomUUID());
    repository.save(original);
    Island first = repository.findById(original.getUniqueId()).orElseThrow(),
        stale = repository.findById(original.getUniqueId()).orElseThrow();
    first.setLocked(true);
    repository.save(first);
    stale.setName("旧快照");
    assertThrows(StorageException.class, () -> repository.save(stale));
    Island actual = repository.findById(original.getUniqueId()).orElseThrow();
    assertTrue(actual.isLocked());
    assertEquals(original.getName(), actual.getName());
  }

  @Test
  void staleSaveCannotResurrectADeletedIsland() {
    Island original = island(UUID.randomUUID());
    repository.save(original);
    Island stale = repository.findById(original.getUniqueId()).orElseThrow();
    repository.delete(original);
    assertThrows(StorageException.class, () -> repository.save(stale));
    assertTrue(repository.findAll().isEmpty());
  }

  @Test
  void staleOwnerCannotDeleteAfterTransfer() {
    Island original = island(UUID.randomUUID());
    repository.save(original);
    Island stale = repository.findById(original.getUniqueId()).orElseThrow();
    original.setOwner(UUID.randomUUID());
    repository.save(original);
    assertThrows(StorageException.class, () -> repository.delete(stale));
    assertEquals(
        original.getOwner(), repository.findById(original.getUniqueId()).orElseThrow().getOwner());
  }

  @Test
  void deleteClearsAllAccessLists() {
    Island original = island(UUID.randomUUID());
    original.getBannedPlayers().add(UUID.randomUUID());
    original.getTrustedPlayers().add(UUID.randomUUID());
    repository.save(original);
    repository.delete(original);
    assertTrue(repository.findAll().isEmpty());
    try (Connection conn = source.getConnection();
        Statement s = conn.createStatement()) {
      for (String table : List.of("members", "bans", "trusts"))
        try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM test_" + table)) {
          assertTrue(rs.next());
          assertEquals(0, rs.getInt(1));
        }
    } catch (SQLException e) {
      fail(e);
    }
  }

  @Test
  void playerAddonDataAndReferencesRoundTrip() {
    var players = new JdbcPlayerRepository(source, "test_");
    SkyPlayer player = new SkyPlayer(UUID.randomUUID());
    player.setIslandId(UUID.randomUUID());
    player.setLastIsland(UUID.randomUUID());
    player.setDeaths(2);
    player.getAddonData().put("测试", "{\"value\":\"中文,内容\"}");
    players.save(player);
    players.save(player);
    SkyPlayer restored = players.findById(player.getUuid()).orElseThrow();
    assertEquals(player.getAddonData(), restored.getAddonData());
    assertEquals(player.getIslandId(), restored.getIslandId());
    assertEquals(player.getLastIsland(), restored.getLastIsland());
    assertEquals(2, restored.getDeaths());
  }

  @Test
  void malformedPrefixCannotReachSql() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new JdbcIslandRepository(source, "x; DROP TABLE homes"));
  }

  @Test
  void publicPageExcludesPrivateHomesAndViewerBans() {
    UUID viewer = UUID.randomUUID();
    Island banned = island(UUID.randomUUID()),
        visible = island(UUID.randomUUID()),
        hidden = island(UUID.randomUUID());
    banned.getBannedPlayers().add(viewer);
    hidden.setLocked(true);
    repository.save(banned);
    repository.save(visible);
    repository.save(hidden);
    var page = repository.publicPage(viewer, 0, 10);
    assertEquals(1, page.rows().size());
    assertEquals(visible.getUniqueId(), page.rows().getFirst().id());
    assertEquals(2, repository.publicPage(UUID.randomUUID(), 0, 10).rows().size());
  }

  @Test
  void publicPaginationHasStableNonOverlappingPages() {
    for (int i = 0; i < 11; i++) repository.save(island(UUID.randomUUID()));
    var first = repository.publicPage(UUID.randomUUID(), 0, 10);
    var last = repository.publicPage(UUID.randomUUID(), 999, 10);
    assertEquals(2, first.pages());
    assertEquals(10, first.rows().size());
    assertEquals(1, last.page());
    assertEquals(1, last.rows().size());
    var ids = new HashSet<UUID>();
    first.rows().forEach(row -> ids.add(row.id()));
    assertFalse(ids.contains(last.rows().getFirst().id()));
  }
}
