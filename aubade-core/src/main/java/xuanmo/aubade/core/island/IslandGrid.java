package xuanmo.aubade.core.island;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import xuanmo.arcartxsuite.api.aubade.island.Island;

/** 当前已加载空岛的空间索引。 */
public class IslandGrid {

  private final Map<String, Map<Long, Map<UUID, Island>>> islandsByChunk =
      new ConcurrentHashMap<>();

  private record Bounds(String world, int minX, int maxX, int minZ, int maxZ) {}

  private final Map<UUID, Bounds> indexedBounds = new ConcurrentHashMap<>();

  /** 注册岛屿的空间索引。 */
  public void registerIsland(Island island) {
    unregisterIsland(island);
    if (island == null || island.getCenter() == null || island.getCenter().getWorld() == null) {
      return;
    }
    World world = island.getCenter().getWorld();
    String worldName = world.getName();
    int minChunkX = Math.floorDiv(island.getCenter().getBlockX() - island.getProtectionRange(), 16);
    int maxChunkX = Math.floorDiv(island.getCenter().getBlockX() + island.getProtectionRange(), 16);
    int minChunkZ = Math.floorDiv(island.getCenter().getBlockZ() - island.getProtectionRange(), 16);
    int maxChunkZ = Math.floorDiv(island.getCenter().getBlockZ() + island.getProtectionRange(), 16);
    Map<Long, Map<UUID, Island>> worldIndex =
        islandsByChunk.computeIfAbsent(worldName, key -> new ConcurrentHashMap<>());
    indexedBounds.put(
        island.getUniqueId(), new Bounds(worldName, minChunkX, maxChunkX, minChunkZ, maxChunkZ));
    for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
      for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
        worldIndex
            .computeIfAbsent(chunkKey(chunkX, chunkZ), key -> new ConcurrentHashMap<>())
            .put(island.getUniqueId(), island);
      }
    }
  }

  /** 移除岛屿的空间索引。 */
  public void unregisterIsland(Island island) {
    if (island == null) return;
    Bounds bounds = indexedBounds.remove(island.getUniqueId());
    if (bounds == null) return;
    var worldIndex = islandsByChunk.get(bounds.world);
    if (worldIndex == null) return;
    for (int x = bounds.minX; x <= bounds.maxX; x++)
      for (int z = bounds.minZ; z <= bounds.maxZ; z++) {
        long key = chunkKey(x, z);
        var bucket = worldIndex.get(key);
        if (bucket != null) {
          bucket.remove(island.getUniqueId());
          if (bucket.isEmpty()) worldIndex.remove(key);
        }
      }
    if (worldIndex.isEmpty()) islandsByChunk.remove(bounds.world);
  }

  /** 通过坐标查找岛屿。 */
  public Optional<Island> getIslandAt(Location location) {
    if (location == null || location.getWorld() == null) {
      return Optional.empty();
    }
    var worldIndex = islandsByChunk.get(location.getWorld().getName());
    if (worldIndex == null) {
      return Optional.empty();
    }
    var bucket = worldIndex.get(chunkKey(location.getBlockX() >> 4, location.getBlockZ() >> 4));
    return bucket == null
        ? Optional.empty()
        : bucket.values().stream().filter(island -> contains(island, location)).findFirst();
  }

  public boolean contains(Island island, Location location) {
    Location center = island.getCenter();
    if (center == null
        || location == null
        || center.getWorld() == null
        || center.getWorld() != location.getWorld()) return false;
    int radius = island.getProtectionRange();
    return location.getX() >= center.getX() - radius
        && location.getX() < center.getX() + radius
        && location.getZ() >= center.getZ() - radius
        && location.getZ() < center.getZ() + radius;
  }

  private long chunkKey(int chunkX, int chunkZ) {
    return (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
  }
}
