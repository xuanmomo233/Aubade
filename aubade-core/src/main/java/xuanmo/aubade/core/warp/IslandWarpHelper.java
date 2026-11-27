package xuanmo.aubade.core.warp;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.*;
import org.bukkit.Location;
import xuanmo.arcartxsuite.api.aubade.island.Island;

/** Warp coordinates are relative to the island origin, never to a pool slot. */
public final class IslandWarpHelper {
  private static final Gson JSON = new Gson();

  private record Warp(double x, double y, double z, float yaw, float pitch) {}

  private IslandWarpHelper() {}

  public static Map<String, Location> getWarps(Island island) {
    Map<String, Location> result = new LinkedHashMap<>();
    Location origin = island.getCenter();
    if (origin == null) return result;
    String v2 = island.getMeta().get("warps.v2");
    if (v2 != null) {
      Map<String, Warp> warps = JSON.fromJson(v2, new TypeToken<Map<String, Warp>>() {}.getType());
      if (warps != null)
        warps.forEach(
            (name, warp) ->
                result.put(
                    name,
                    new Location(
                        origin.getWorld(),
                        origin.getX() + warp.x,
                        warp.y,
                        origin.getZ() + warp.z,
                        warp.yaw,
                        warp.pitch)));
    }
    return result;
  }

  public static void setWarp(Island island, String name, Location location) {
    if (name == null || name.isBlank() || name.length() > 64)
      throw new IllegalArgumentException("传送点名称长度应为 1~64");
    Map<String, Location> warps = getWarps(island);
    warps.put(name, location);
    saveWarps(island, warps);
  }

  public static void removeWarp(Island island, String name) {
    Map<String, Location> warps = getWarps(island);
    warps.remove(name);
    saveWarps(island, warps);
  }

  public static void saveWarps(Island island, Map<String, Location> warps) {
    Map<String, Warp> relative = new LinkedHashMap<>();
    Location center = island.getCenter();
    if (center == null) throw new IllegalArgumentException("岛屿运行位置尚未解析");
    warps.forEach(
        (name, loc) -> {
          if (loc.getWorld() != center.getWorld()
              || !Double.isFinite(loc.getX())
              || !Double.isFinite(loc.getY())
              || !Double.isFinite(loc.getZ())
              || Math.abs(loc.getX() - center.getX()) >= island.getProtectionRange()
              || Math.abs(loc.getZ() - center.getZ()) >= island.getProtectionRange())
            throw new IllegalArgumentException("传送点必须位于岛屿可用范围内");
          relative.put(
              name,
              new Warp(
                  loc.getX() - center.getX(),
                  loc.getY(),
                  loc.getZ() - center.getZ(),
                  loc.getYaw(),
                  loc.getPitch()));
        });
    island.getMeta().put("warps.v2", JSON.toJson(relative));
    island.getMeta().remove("warps");
  }
}
