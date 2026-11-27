package xuanmo.aubade.core.island;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import xuanmo.arcartxsuite.api.aubade.addon.GameModeAddon;
import xuanmo.arcartxsuite.api.aubade.island.Island;

/** Durable identity is independent of whether its Bukkit world is loaded. */
public final class StoredIsland extends Island {
  private final long createdAt;
  private final String modeId;
  private String worldName;

  public StoredIsland(
      UUID id,
      UUID owner,
      Location center,
      int protection,
      int range,
      World world,
      GameModeAddon mode,
      String modeId,
      String worldName,
      long createdAt) {
    super(id, owner, center, protection, range, world, mode);
    this.createdAt = createdAt;
    this.modeId = modeId;
    this.worldName = worldName;
  }

  @Override
  public long getCreatedTime() {
    return createdAt;
  }

  @Override
  public boolean inProtectionRange(Location location) {
    Location center = getCenter();
    if (center == null
        || location == null
        || center.getWorld() == null
        || center.getWorld() != location.getWorld()) return false;
    int radius = getProtectionRange();
    return location.getX() >= center.getX() - radius
        && location.getX() < center.getX() + radius
        && location.getZ() >= center.getZ() - radius
        && location.getZ() < center.getZ() + radius;
  }

  public String modeId() {
    return modeId;
  }

  public String worldName() {
    return worldName;
  }

  @Override
  public void setWorld(World world) {
    super.setWorld(world);
    if (world != null) worldName = world.getName();
  }

  @Override
  public void setCenter(Location center) {
    super.setCenter(center);
    if (center != null && center.getWorld() != null) worldName = center.getWorld().getName();
  }

  public static String modeId(Island island) {
    return island instanceof StoredIsland stored
        ? stored.modeId()
        : island.getGameMode() != null ? island.getGameMode().getGameModeId() : "skyblock";
  }

  public static String worldName(Island island) {
    return island instanceof StoredIsland stored
        ? stored.worldName()
        : island.getWorld() != null ? island.getWorld().getName() : "";
  }
}
