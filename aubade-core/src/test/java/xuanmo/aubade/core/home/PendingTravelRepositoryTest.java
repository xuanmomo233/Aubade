package xuanmo.aubade.core.home;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import xuanmo.aubade.core.storage.StorageManager;

class PendingTravelRepositoryTest {
  @TempDir Path directory;
  SQLiteDataSource source;
  PendingTravelRepository repository;

  @BeforeEach
  void setup() throws Exception {
    source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + directory.resolve("data.db"));
    try (Connection c = source.getConnection()) {
      StorageManager.initializeSchema(c, "aubade_");
    }
    repository = new PendingTravelRepository(source, "aubade_");
  }

  @Test
  void wrongNodeDoesNotConsumeAndCorrectNodeConsumesOnce() {
    UUID player = UUID.randomUUID(), island = UUID.randomUUID();
    repository.put(player, island, "home-2", "仓库");
    long now = System.currentTimeMillis();
    assertTrue(repository.poll(player, "lobby", now).isEmpty());
    var arrival = repository.poll(player, "home-2", now).orElseThrow();
    assertEquals(island, arrival.island());
    assertEquals("仓库", arrival.warp());
    assertTrue(repository.poll(player, "home-2", now).isEmpty());
  }

  @Test
  void expiredActionsAreDiscarded() {
    UUID player = UUID.randomUUID();
    repository.put(player, UUID.randomUUID(), "home");
    assertTrue(repository.poll(player, "home", System.currentTimeMillis() + 120001).isEmpty());
    assertTrue(repository.poll(player, "home", System.currentTimeMillis()).isEmpty());
  }

  @Test
  void latestRequestReplacesPriorDestination() {
    UUID player = UUID.randomUUID(), target = UUID.randomUUID();
    repository.put(player, UUID.randomUUID(), "first");
    repository.put(player, target, "second");
    assertTrue(repository.poll(player, "first", System.currentTimeMillis()).isEmpty());
    assertEquals(
        target,
        repository.poll(player, "second", System.currentTimeMillis()).orElseThrow().island());
  }
}
