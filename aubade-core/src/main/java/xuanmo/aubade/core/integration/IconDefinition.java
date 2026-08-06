package xuanmo.aubade.core.integration;

import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import xuanmo.arcartxsuite.api.bridge.ItemBridgeAPI;
import xuanmo.arcartxsuite.api.item.ItemSourceRegistry;

/**
 * 统一图标定义，支持原版材质与第三方物品插件（MythicMobs / NeigeItems / Overture / MMOItems）。
 * <p>
 * 配置格式（字符串前缀区分来源）：
 * <ul>
 *   <li>{@code material:STONE} 或 {@code STONE} —— 原版材质</li>
 *   <li>{@code mythic:zombie_king_sword} —— MythicMobs 物品</li>
 *   <li>{@code neige:custom_sword} —— NeigeItems 物品</li>
 *   <li>{@code overture:gem_pack} —— Overture 物品</li>
 *   <li>{@code mmo:armor/helmet} —— MMOItems 物品（type/id 格式）</li>
 * </ul>
 * 不带前缀的纯材质名（如 {@code STONE}）按原版处理，兼容旧配置。
 */
public final class IconDefinition {

  /** 图标来源类型 */
  public enum Source {
    MATERIAL,
    MYTHIC,
    NEIGE,
    OVERTURE,
    MMO
  }

  private final Source source;
  private final String value;
  /** MMOItems 的 type，仅 source=MMO 时有意义 */
  private final String mmoType;
  /** 原版材质回退值，仅 source=MATERIAL 时有意义 */
  private final @Nullable Material fallbackMaterial;

  private IconDefinition(Source source, String value, String mmoType, @Nullable Material fallbackMaterial) {
    this.source = source;
    this.value = value;
    this.mmoType = mmoType;
    this.fallbackMaterial = fallbackMaterial;
  }

  /**
   * 从配置字符串解析图标定义。
   *
   * @param raw 配置值，如 {@code "material:STONE"}、{@code "mythic:xxx"}、{@code "STONE"}
   * @return IconDefinition，解析失败时回退到 GRASS_BLOCK
   */
  public static @NotNull IconDefinition parse(@Nullable String raw) {
    if (raw == null || raw.isBlank()) {
      return new IconDefinition(Source.MATERIAL, "GRASS_BLOCK", null, Material.GRASS_BLOCK);
    }
    String trimmed = raw.trim();
    int colon = trimmed.indexOf(':');
    if (colon <= 0) {
      // 无前缀，按原版材质处理
      Material mat = Material.matchMaterial(trimmed);
      return new IconDefinition(Source.MATERIAL, trimmed, null, mat != null ? mat : Material.GRASS_BLOCK);
    }
    String prefix = trimmed.substring(0, colon).toLowerCase();
    String rest = trimmed.substring(colon + 1);
    return switch (prefix) {
      case "material" -> {
        Material mat = Material.matchMaterial(rest);
        yield new IconDefinition(Source.MATERIAL, rest, null, mat != null ? mat : Material.GRASS_BLOCK);
      }
      case "mythic" -> new IconDefinition(Source.MYTHIC, rest, null, null);
      case "neige" -> new IconDefinition(Source.NEIGE, rest, null, null);
      case "overture" -> new IconDefinition(Source.OVERTURE, rest, null, null);
      case "mmo" -> {
        // mmo:type/id
        int slash = rest.indexOf('/');
        if (slash > 0) {
          yield new IconDefinition(Source.MMO, rest.substring(slash + 1), rest.substring(0, slash), null);
        }
        yield new IconDefinition(Source.MMO, rest, null, null);
      }
      default -> {
        // 未知前缀，尝试按原版材质处理
        Material mat = Material.matchMaterial(trimmed);
        yield new IconDefinition(Source.MATERIAL, trimmed, null, mat != null ? mat : Material.GRASS_BLOCK);
      }
    };
  }

  /** 从原版 Material 构造（兼容旧 API） */
  public static @NotNull IconDefinition of(@NotNull Material material) {
    return new IconDefinition(Source.MATERIAL, material.name(), null, material);
  }

  public Source source() {
    return source;
  }

  public String value() {
    return value;
  }

  public String mmoType() {
    return mmoType;
  }

  /** 原版材质（仅 source=MATERIAL 时返回非 null） */
  public @Nullable Material material() {
    return fallbackMaterial;
  }

  /**
   * 通过 ItemSourceRegistry 解析为 ItemStack。
   *
   * @param registry 物品来源注册表，为 null 时仅原版材质可用
   * @return ItemStack，解析失败时回退到 GRASS_BLOCK
   */
  public @NotNull ItemStack resolveItemStack(@Nullable ItemSourceRegistry registry) {
    return switch (source) {
      case MATERIAL -> fallbackMaterial != null
          ? new ItemStack(fallbackMaterial)
          : new ItemStack(Material.GRASS_BLOCK);
      case MYTHIC -> {
        if (registry != null && registry.mythicBridgeAvailable()) {
          ItemStack item = registry.generateMythicItem(value, 1);
          yield item != null ? item : new ItemStack(Material.GRASS_BLOCK);
        }
        yield new ItemStack(Material.GRASS_BLOCK);
      }
      case NEIGE -> {
        if (registry != null && registry.neigeBridgeAvailable()) {
          ItemStack item = registry.generateNeigeItem(value, 1);
          yield item != null ? item : new ItemStack(Material.GRASS_BLOCK);
        }
        yield new ItemStack(Material.GRASS_BLOCK);
      }
      case OVERTURE -> {
        if (registry != null && registry.overtureBridgeAvailable()) {
          ItemStack item = registry.generateOvertureItem(value, null, 1);
          yield item != null ? item : new ItemStack(Material.GRASS_BLOCK);
        }
        yield new ItemStack(Material.GRASS_BLOCK);
      }
      case MMO -> {
        if (registry != null && registry.mmoBridgeAvailable() && mmoType != null) {
          ItemStack item = registry.generateMmoItem(mmoType, value, 1);
          yield item != null ? item : new ItemStack(Material.GRASS_BLOCK);
        }
        yield new ItemStack(Material.GRASS_BLOCK);
      }
    };
  }

  /**
   * 解析为 ArcartX 客户端可识别的 itemJson 字符串，用于 UI 物品展示。
   *
   * @param registry 物品来源注册表（可空）
   * @param itemBridge ItemStack→JSON 桥接（可空）
   * @return JSON 字符串；桥接不可用时返回原版物品的简易 JSON
   */
  public @NotNull String resolveJson(@Nullable ItemSourceRegistry registry, @Nullable ItemBridgeAPI itemBridge) {
    ItemStack stack = resolveItemStack(registry);
    if (itemBridge != null && itemBridge.isAvailable()) {
      Optional<String> json = itemBridge.itemToJson(stack);
      if (json.isPresent()) {
        return json.get();
      }
    }
    // 桥接不可用时的回退：构造简易原版 JSON
    Material mat = stack.getType();
    return "{\"id\":\"minecraft:" + mat.name().toLowerCase() + "\",\"Count\":1}";
  }

  @Override
  public String toString() {
    return switch (source) {
      case MATERIAL -> "material:" + value;
      case MYTHIC -> "mythic:" + value;
      case NEIGE -> "neige:" + value;
      case OVERTURE -> "overture:" + value;
      case MMO -> mmoType != null ? "mmo:" + mmoType + "/" + value : "mmo:" + value;
    };
  }
}
