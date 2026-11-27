package xuanmo.aubade.core.home;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HomeConfigurationTest {
  @Test
  void defaultsReserveSimulationMargin() {
    var c = HomeConfiguration.load(new YamlConfiguration());
    assertEquals(3, c.tiers().size());
    assertTrue(c.tier(2).radius() <= c.slotSize() / 2 - c.simulationDistance() * 16);
  }

  @Test
  void rejectsUnalignedSlots() {
    var y = new YamlConfiguration();
    y.set("world.pool.slot-size", 513);
    assertThrows(IllegalArgumentException.class, () -> HomeConfiguration.load(y));
  }

  @Test
  void rejectsNonSquareWorldCapacity() {
    var y = new YamlConfiguration();
    y.set("world.pool.islands-per-world", 15);
    assertThrows(IllegalArgumentException.class, () -> HomeConfiguration.load(y));
  }

  @Test
  void rejectsUnsafePrefix() {
    var y = new YamlConfiguration();
    y.set("world.pool.world-prefix", "../world");
    assertThrows(IllegalArgumentException.class, () -> HomeConfiguration.load(y));
  }

  @Test
  void rejectsNonFinitePrice() {
    var y = new YamlConfiguration();
    y.set("island.create-price", Double.NaN);
    assertThrows(IllegalArgumentException.class, () -> HomeConfiguration.load(y));
  }

  @Test
  void crossServerNeedsAnExplicitProxyName() {
    var y = new YamlConfiguration();
    y.set("island.cross-server.enabled", true);
    assertThrows(IllegalArgumentException.class, () -> HomeConfiguration.load(y));
  }
}
