package xuanmo.aubade.core.home;

import java.util.*;
import org.bukkit.configuration.ConfigurationSection;

public record HomeConfiguration(
    String worldPrefix,
    int slotsPerWorld,
    int slotSize,
    int simulationDistance,
    int maxWorlds,
    long unloadSeconds,
    long sweepSeconds,
    double createPrice,
    String currency,
    int warmupSeconds,
    int cooldownSeconds,
    boolean interruptOnMove,
    boolean interruptOnDamage,
    boolean crossServer,
    String serverName,
    List<Tier> tiers) {
  public record Tier(int level, String name, int radius, double price) {}

  public static HomeConfiguration load(ConfigurationSection yaml) {
    List<Tier> tiers = new ArrayList<>();
    for (Map<?, ?> raw : yaml.getMapList("island.tiers")) {
      tiers.add(
          new Tier(
              number(raw, "level").intValue(),
              Objects.toString(raw.get("name"), "空岛"),
              number(raw, "radius").intValue(),
              number(raw, "upgrade-price").doubleValue()));
    }
    if (tiers.isEmpty())
      tiers.addAll(
          List.of(
              new Tier(0, "初始空岛", 96, 0),
              new Tier(1, "中型空岛", 192, 5000),
              new Tier(2, "大型空岛", 336, 20000)));
    var config =
        new HomeConfiguration(
            yaml.getString("world.pool.world-prefix", "aubade_island_"),
            yaml.getInt("world.pool.islands-per-world", 16),
            yaml.getInt("world.pool.slot-size", 1024),
            yaml.getInt("world.pool.simulation-distance", 10),
            yaml.getInt("world.pool.max-worlds", 16),
            yaml.getLong("world.pool.unload-delay-seconds", 300),
            yaml.getLong("world.pool.sweep-interval-seconds", 20),
            yaml.getDouble("island.create-price", 0),
            yaml.getString("island.currency", "money"),
            yaml.getInt("island.teleport.warmup-seconds", 3),
            yaml.getInt("island.teleport.cooldown-seconds", 60),
            yaml.getBoolean("island.teleport.interrupt-on-move", true),
            yaml.getBoolean("island.teleport.interrupt-on-damage", true),
            yaml.getBoolean("island.cross-server.enabled", false),
            yaml.getString("island.cross-server.server-name", ""),
            List.copyOf(tiers));
    config.validate();
    return config;
  }

  private static Number number(Map<?, ?> map, String key) {
    Object value = map.get(key);
    if (!(value instanceof Number number))
      throw new IllegalArgumentException("island.tiers 缺少数字字段: " + key);
    return number;
  }

  public void validate() {
    if (!worldPrefix.matches("[A-Za-z][A-Za-z0-9_]{0,39}_"))
      throw new IllegalArgumentException("world.pool.world-prefix 必须是以字母开头、下划线结尾的安全世界名前缀");
    int side = (int) Math.sqrt(slotsPerWorld);
    if (slotsPerWorld < 1 || side * side != slotsPerWorld || slotsPerWorld > 256)
      throw new IllegalArgumentException("world.pool.islands-per-world 必须是 1~256 内的完全平方数");
    if (slotSize < 512 || slotSize > 8192 || slotSize % 512 != 0)
      throw new IllegalArgumentException("world.pool.slot-size 必须是 512 的倍数，且不超过 8192");
    if (simulationDistance < 2
        || simulationDistance > 32
        || maxWorlds < 1
        || maxWorlds > 1024
        || unloadSeconds < 0
        || sweepSeconds < 1
        || warmupSeconds < 0
        || cooldownSeconds < 0) throw new IllegalArgumentException("空岛世界池或传送配置超出允许范围");
    if (!Double.isFinite(createPrice) || createPrice < 0)
      throw new IllegalArgumentException("island.create-price 必须是非负有限数");
    if (crossServer && (serverName.isBlank() || !serverName.matches("[A-Za-z0-9_.-]{1,64}")))
      throw new IllegalArgumentException("跨服空岛需要填写准确的代理子服名 island.cross-server.server-name");
    int lastRadius = 0;
    for (int i = 0; i < tiers.size(); i++) {
      Tier tier = tiers.get(i);
      if (tier.level != i
          || tier.radius <= lastRadius
          || tier.radius > slotSize / 2 - simulationDistance * 16
          || !Double.isFinite(tier.price)
          || tier.price < 0)
        throw new IllegalArgumentException("island.tiers 需要连续等级、递增半径，且保留模拟距离安全边距");
      lastRadius = tier.radius;
    }
  }

  public Tier tier(int level) {
    return tiers.get(Math.max(0, Math.min(level, tiers.size() - 1)));
  }
}
