package xuanmo.aubade.core.island;

import static org.junit.jupiter.api.Assertions.*;

import be.seeseemelk.mockbukkit.*;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.*;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.aubade.core.warp.IslandWarpHelper;

class IslandBoundaryAndWarpTest {
  ServerMock server;
  World world;

  @BeforeEach
  void setup() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
  }

  @AfterEach
  void teardown() {
    MockBukkit.unmock();
  }

  private Island island(double x, int radius) {
    return new StoredIsland(
        UUID.randomUUID(),
        UUID.randomUUID(),
        new Location(world, x, 64, 0),
        radius,
        336,
        world,
        null,
        "skyblock",
        "world",
        1);
  }

  @Test
  void touchingIslandsShareChunkWithoutLosingProtection() {
    Island a = island(0, 100), b = island(200, 100);
    IslandGrid grid = new IslandGrid();
    grid.registerIsland(a);
    grid.registerIsland(b);
    assertEquals(
        a.getUniqueId(),
        grid.getIslandAt(new Location(world, 99, 300, 0)).orElseThrow().getUniqueId());
    assertEquals(
        b.getUniqueId(),
        grid.getIslandAt(new Location(world, 100, -40, 0)).orElseThrow().getUniqueId());
    assertTrue(a.inProtectionRange(new Location(world, 99, 300, 0)));
    assertFalse(a.inProtectionRange(new Location(world, 100, 64, 0)));
  }

  @Test
  void movingAnIslandRemovesItsOldIndex() {
    Island island = island(0, 96);
    IslandGrid grid = new IslandGrid();
    grid.registerIsland(island);
    island.setCenter(new Location(world, 2048, 64, 2048));
    grid.registerIsland(island);
    assertTrue(grid.getIslandAt(new Location(world, 0, 64, 0)).isEmpty());
    assertEquals(
        island.getUniqueId(),
        grid.getIslandAt(new Location(world, 2048, 300, 2048)).orElseThrow().getUniqueId());
  }

  @Test
  void warpFollowsNewSlotAndWorldAndKeepsQuotedNames() {
    Island island = island(1536, 96);
    island.setCenter(new Location(world, 1536, 64, 1536));
    IslandWarpHelper.setWarp(island, "含,引号\"的点", new Location(world, 1540.25, 70, 1530.5, 90, 10));
    World next = server.addSimpleWorld("other-pool");
    island.setWorld(next);
    island.setCenter(new Location(next, 2560, 64, 2560));
    Location warp = IslandWarpHelper.getWarps(island).get("含,引号\"的点");
    assertEquals(next, warp.getWorld());
    assertEquals(2564.25, warp.getX());
    assertEquals(2554.5, warp.getZ());
    assertEquals(70, warp.getY());
    assertFalse(island.getMeta().get("warps.v2").contains("world"));
  }
}
