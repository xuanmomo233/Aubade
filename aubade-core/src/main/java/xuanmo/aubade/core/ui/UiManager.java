package xuanmo.aubade.core.ui;

import java.io.File;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import xuanmo.arcartxsuite.api.bridge.PacketBridgeAPI;
import xuanmo.aubade.core.AubadeCore;

public class UiManager {
  private final AubadeCore core;
  private final Logger logger;
  private final @Nullable PacketBridgeAPI packetBridge;
  private final Map<String, String> runtimeIds = new HashMap<>();
  private final Map<String, Consumer<Player>> openCallbacks = new HashMap<>();
  private final Set<Key> confirmed = new HashSet<>();
  private final Map<Key, Pending> pending = new HashMap<>();

  private record Key(UUID player, String ui) {}

  private record Pending(String handler, Object payload, long created) {}

  private boolean closed;

  public UiManager(AubadeCore core) {
    this.core = core;
    logger = core.getLogger();
    packetBridge = core.packetBridge();
    if (isUiAvailable()) {
      logger.info("[UI] 已接入 ArcartX 客户端 UI 桥接。");
      core.repeat(
          () -> {
            long cutoff = System.currentTimeMillis() - 30000;
            pending
                .entrySet()
                .removeIf(
                    entry ->
                        entry.getValue().created < cutoff
                            || core.getServer().getPlayer(entry.getKey().player) == null);
            confirmed.removeIf(key -> core.getServer().getPlayer(key.player) == null);
          },
          20,
          20);
    } else logger.warning("[UI] ArcartX UI 桥接不可用，UI 功能已降级。");
  }

  public boolean isUiAvailable() {
    return !closed && packetBridge != null && packetBridge.isAvailable();
  }

  public boolean registerUi(String name, String uiId, File file) {
    if (!isUiAvailable()) return false;
    try {
      var result = packetBridge.registerOrReloadUi(uiId, file);
      if (result.success() && result.runtimeUiId() != null && !result.runtimeUiId().isBlank()) {
        runtimeIds.put(uiId, result.runtimeUiId());
        return true;
      }
      return false;
    } catch (Exception e) {
      logger.warning("[UI] 注册 UI 失败 [" + uiId + "]: " + e.getMessage());
      return false;
    }
  }

  public boolean openUi(Player player, String uiId) {
    if (!isUiAvailable()) return false;
    try {
      return packetBridge.openUi(player, runtimeIds.getOrDefault(uiId, uiId));
    } catch (Exception e) {
      logger.warning("[UI] 打开 UI 失败 [" + uiId + "]: " + e.getMessage());
      return false;
    }
  }

  /** Payload follows a client-confirmed open, rather than the API's close callback. */
  public boolean openUi(Player player, String uiId, String handler, Object payload) {
    if (!isUiAvailable()) return false;
    String runtime = runtimeIds.getOrDefault(uiId, uiId);
    Key key = new Key(player.getUniqueId(), runtime);
    if (confirmed.contains(key) && packetBridge.isUiOpen(player, runtime))
      return sendPacket(player, uiId, handler, payload);
    try {
      if (!ensureOpenCallback(runtime)) return false;
      boolean opening = pending.containsKey(key);
      pending.put(key, new Pending(handler, payload, System.currentTimeMillis()));
      if (opening) return true;
      if (packetBridge.openUi(player, runtime)) return true;
      pending.remove(key);
      return false;
    } catch (Exception e) {
      pending.remove(key);
      logger.warning("[UI] 打开 UI 失败 [" + uiId + "]: " + e.getMessage());
      return false;
    }
  }

  private boolean ensureOpenCallback(String runtime) {
    if (openCallbacks.containsKey(runtime)) return true;
    Consumer<Player> callback =
        player -> {
          if (closed || core.stopping() || !packetBridge.isUiOpen(player, runtime)) return;
          Key key = new Key(player.getUniqueId(), runtime);
          confirmed.add(key);
          Pending data = pending.remove(key);
          if (data != null) packetBridge.sendPacket(player, runtime, data.handler, data.payload);
        };
    if (!packetBridge.registerUiOpenCallback(runtime, callback)) return false;
    openCallbacks.put(runtime, callback);
    packetBridge.registerUiCloseCallback(
        runtime,
        player -> {
          Key key = new Key(player.getUniqueId(), runtime);
          if (confirmed.remove(key)) pending.remove(key);
        });
    return true;
  }

  public boolean closeUi(Player player, String uiId) {
    if (!isUiAvailable()) return false;
    String runtime = runtimeIds.getOrDefault(uiId, uiId);
    Key key = new Key(player.getUniqueId(), runtime);
    pending.remove(key);
    confirmed.remove(key);
    return packetBridge.closeUi(player, runtime);
  }

  public boolean sendPacket(Player player, String uiId, String handler, Object payload) {
    if (!isUiAvailable()) return false;
    try {
      return packetBridge.sendPacket(player, runtimeIds.getOrDefault(uiId, uiId), handler, payload);
    } catch (Exception e) {
      logger.warning("[UI] 发送 Packet 失败 [" + uiId + "]: " + e.getMessage());
      return false;
    }
  }

  public void close() {
    if (closed) return;
    closed = true;
    if (packetBridge != null) {
      openCallbacks.forEach(packetBridge::unregisterUiOpenCallback);
      for (String runtime : Set.copyOf(runtimeIds.values())) {
        for (Player player : core.getServer().getOnlinePlayers())
          if (packetBridge.isUiOpen(player, runtime)) packetBridge.closeUi(player, runtime);
        packetBridge.unregisterUi(runtime);
      }
    }
    pending.clear();
    confirmed.clear();
    openCallbacks.clear();
    runtimeIds.clear();
  }
}
