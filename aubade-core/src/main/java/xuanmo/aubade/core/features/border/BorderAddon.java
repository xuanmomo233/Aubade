package xuanmo.aubade.core.features.border;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.addon.AddonDescriptor;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.features.AbstractFeatureAddon;

/** Shows the current island's build boundary on the player's client. */
public final class BorderAddon extends AbstractFeatureAddon {
  private record Area(UUID island, UUID world, double x, double z, int radius) {}

  private record Applied(Area area, WorldBorder border) {}

  private final Map<UUID, Applied> active = new HashMap<>();

  public BorderAddon(AubadeCore core) {
    super(
        core,
        AddonDescriptor.builder("border")
            .name("空岛边界")
            .version("1.0.0")
            .mainClass(BorderAddon.class.getName())
            .build());
  }

  @Override
  public String getFeatureId() {
    return "border";
  }

  @Override
  public String getFriendlyName() {
    return "空岛边界";
  }

  @Override
  public void onEnable() {
    super.onEnable();
    core.repeat(this::refresh, 1L, 10L);
  }

  @Override
  public void onDisable() {
    for (Player player : Bukkit.getOnlinePlayers()) clear(player);
    active.clear();
    super.onDisable();
  }

  private void refresh() {
    active.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
    for (Player player : Bukkit.getOnlinePlayers()) {
      Island island = getIslandManager().getIslandAt(player.getLocation()).orElse(null);
      if (island == null || island.getCenter() == null || island.getWorld() != player.getWorld()) {
        clear(player);
        continue;
      }
      var center = island.getCenter();
      Area area =
          new Area(
              island.getUniqueId(),
              player.getWorld().getUID(),
              center.getX(),
              center.getZ(),
              island.getProtectionRange());
      Applied previous = active.get(player.getUniqueId());
      if (previous != null
          && previous.area().equals(area)
          && player.getWorldBorder() == previous.border()) continue;
      WorldBorder border = Bukkit.createWorldBorder();
      border.setCenter(area.x(), area.z());
      border.setSize(area.radius() * 2.0);
      border.setDamageAmount(0);
      border.setDamageBuffer(0);
      border.setWarningDistance(5);
      player.setWorldBorder(border);
      active.put(player.getUniqueId(), new Applied(area, border));
    }
  }

  private void clear(Player player) {
    Applied previous = active.remove(player.getUniqueId());
    if (previous != null && player.getWorldBorder() == previous.border()) {
      player.setWorldBorder(null);
    }
  }
}
