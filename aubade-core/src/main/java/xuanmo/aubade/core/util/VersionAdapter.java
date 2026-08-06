package xuanmo.aubade.core.util;

import java.util.Locale;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.WorldBorder;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Biome;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bukkit 跨版本适配工具。
 * <p>
 * 处理不同 Paper/Spigot 版本间 API 变动，覆盖 1.20.1 ~ 1.21+ 的已知差异：
 * <ul>
 *   <li>1.20.6+：{@code PluginMeta} 替代 {@code PluginDescriptionFile.getVersion()}</li>
 *   <li>1.21+：{@code Attribute.MAX_HEALTH} 替代 {@code Attribute.GENERIC_MAX_HEALTH}（旧枚举被移除）</li>
 *   <li>1.20.2+：{@code Bukkit.createWorldBorder()} 与 {@code Player.setWorldBorder(WorldBorder)} 引入</li>
 *   <li>1.21+：Biome 枚举值变化（如 {@code PLAINS} 仍可用，但部分自定义 biome 需走 Registry）</li>
 * </ul>
 * 所有方法均通过异常控制流做版本探测，避免编译期硬依赖某一版本的 API。
 */
public final class VersionAdapter {

  private static final Logger logger = Logger.getLogger("Aubade");

  /** 缓存的 Attribute 枚举常量（GENERIC_MAX_HEALTH 或 MAX_HEALTH） */
  private static volatile Object cachedMaxHealthAttribute;

  /** 缓存的服务器主版本号（如 20 表示 1.20.x），-1 表示未探测 */
  private static volatile int cachedMajorVersion = -1;

  private VersionAdapter() {
  }

  // ─── 版本探测 ──────────────────────────────────────────────

  /**
   * 获取服务器主版本号（如 20 表示 1.20.x，21 表示 1.21.x）。
   * 通过 {@code Bukkit.getBukkitVersion()} 解析，失败返回 -1。
   */
  public static int getMajorVersion() {
    if (cachedMajorVersion >= 0) {
      return cachedMajorVersion;
    }
    try {
      String version = Bukkit.getBukkitVersion(); // e.g. "1.20.1-R0.1-SNAPSHOT"
      String[] parts = version.split("\\.");
      if (parts.length >= 2) {
        cachedMajorVersion = Integer.parseInt(parts[1]);
        return cachedMajorVersion;
      }
    } catch (Exception ignored) {
    }
    cachedMajorVersion = 0;
    return 0;
  }

  /**
   * 判断服务器版本是否 >= 指定主版本号。
   *
   * @param major 目标主版本号（如 21 表示 1.21+）
   */
  public static boolean isAtLeast(int major) {
    return getMajorVersion() >= major;
  }

  // ─── Attribute 适配 ────────────────────────────────────────

  /**
   * 获取实体的最大生命值。
   * <p>
   * 版本兼容：
   * <ul>
   *   <li>1.21+：使用 {@code Attribute.MAX_HEALTH}</li>
   *   <li>1.20.x：使用 {@code Attribute.GENERIC_MAX_HEALTH}</li>
   *   <li>回退：{@code LivingEntity.getMaxHealth()}</li>
   * </ul>
   */
  public static double getMaxHealth(LivingEntity entity) {
    AttributeInstance attr = entity.getAttribute(getMaxHealthAttribute());
    if (attr != null) {
      return attr.getValue();
    }
    return entity.getMaxHealth();
  }

  /**
   * 设置玩家生命值，自动限制在最大值内。
   */
  public static void setHealthSafe(Player player, double health) {
    double max = getMaxHealth(player);
    player.setHealth(Math.min(health, max));
  }

  /**
   * 获取当前版本可用的 MAX_HEALTH Attribute 枚举常量。
   * 1.21+ 优先用 {@code Attribute.MAX_HEALTH}，旧版本回退到 {@code Attribute.GENERIC_MAX_HEALTH}。
   */
  @SuppressWarnings("unchecked")
  private static Attribute getMaxHealthAttribute() {
    Object cached = cachedMaxHealthAttribute;
    if (cached != null) {
      return (Attribute) cached;
    }
    // 1.21+ 优先尝试 MAX_HEALTH（无 GENERIC_ 前缀的新枚举）
    try {
      Attribute attr = Attribute.valueOf("MAX_HEALTH");
      cachedMaxHealthAttribute = attr;
      return attr;
    } catch (IllegalArgumentException ignored) {
      // 旧版本没有 MAX_HEALTH，继续尝试 GENERIC_MAX_HEALTH
    }
    // 1.20.x 用 GENERIC_MAX_HEALTH
    try {
      Attribute attr = Attribute.valueOf("GENERIC_MAX_HEALTH");
      cachedMaxHealthAttribute = attr;
      return attr;
    } catch (IllegalArgumentException ignored) {
    }
    // 极端回退：通过反射遍历枚举值，找包含 MAX_HEALTH 的常量
    for (Attribute attr : Attribute.values()) {
      if (attr.name().contains("MAX_HEALTH")) {
        cachedMaxHealthAttribute = attr;
        return attr;
      }
    }
    throw new IllegalStateException("无法找到 MAX_HEALTH Attribute 枚举常量");
  }

  // ─── PluginMeta 适配 ───────────────────────────────────────

  /**
   * 获取插件版本字符串。
   * <p>
   * 1.20.6+ 推荐使用 {@code PluginMeta.getVersion()}，旧版本用 {@code PluginDescriptionFile.getVersion()}。
   */
  public static String getPluginVersion(JavaPlugin plugin) {
    try {
      // 1.20.6+ 推荐方式
      return plugin.getPluginMeta().getVersion();
    } catch (NoSuchMethodError e) {
      return plugin.getDescription().getVersion();
    }
  }

  // ─── WorldBorder 适配 ──────────────────────────────────────

  /**
   * 创建新的 WorldBorder 实例。
   * <p>
   * 1.20.2+ 提供 {@code Bukkit.createWorldBorder()}，旧版本返回 null。
   *
   * @return WorldBorder 实例，旧版本不支持时返回 null
   */
  public static WorldBorder createWorldBorder() {
    try {
      return Bukkit.createWorldBorder();
    } catch (NoSuchMethodError e) {
      logger.warning("[VersionAdapter] 当前服务器版本不支持 Bukkit.createWorldBorder()（需要 1.20.2+），WorldBorder 功能已降级。");
      return null;
    }
  }

  /**
   * 为玩家设置独立的 WorldBorder。
   * <p>
   * 1.20.2+ 提供 {@code Player.setWorldBorder(WorldBorder)}，旧版本静默忽略。
   *
   * @return true 表示设置成功，false 表示版本不支持或 border 为 null
   */
  public static boolean setPlayerWorldBorder(Player player, WorldBorder border) {
    if (border == null) {
      return false;
    }
    try {
      player.setWorldBorder(border);
      return true;
    } catch (NoSuchMethodError e) {
      logger.warning("[VersionAdapter] 当前服务器版本不支持 Player.setWorldBorder()（需要 1.20.2+）。");
      return false;
    }
  }

  /**
   * 清除玩家的自定义 WorldBorder（恢复到世界默认边界）。
   * <p>
   * 1.20.2+ 传 null 即可清除，旧版本静默忽略。
   */
  public static void clearPlayerWorldBorder(Player player) {
    try {
      player.setWorldBorder(null);
    } catch (NoSuchMethodError ignored) {
    }
  }

  // ─── Biome 适配 ────────────────────────────────────────────

  /**
   * 通过名称解析 Biome 枚举值。
   * <p>
   * 1.21+ 部分自定义 biome 可能不在枚举中，需要走 Registry。当前实现优先用枚举valueOf，
   * 失败时返回 null（调用方应处理 null 回退）。
   *
   * @param biomeKey biome 名称（不区分大小写，如 "plains" / "DESERT"）
   * @return Biome 枚举值，解析失败返回 null
   */
  public static Biome matchBiome(String biomeKey) {
    if (biomeKey == null || biomeKey.isBlank()) {
      return null;
    }
    try {
      return Biome.valueOf(biomeKey.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException ignored) {
      // 枚举中不存在，尝试通过 Registry 查找（1.21+）
      try {
        var registry = Bukkit.getRegistry(Biome.class);
        if (registry != null) {
          NamespacedKey key = NamespacedKey.minecraft(biomeKey.toLowerCase(Locale.ROOT));
          Biome result = registry.get(key);
          if (result != null) {
            return result;
          }
        }
      } catch (Exception registryEx) {
        // Registry 查找失败，静默忽略
      }
      return null;
    }
  }
}
