package xuanmo.aubade.core.ui.packet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.arcartxsuite.api.aubade.island.IslandMember;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.island.IslandManagerImpl;
import xuanmo.aubade.core.warp.IslandWarpHelper;

public class IslandUiPacketHandler extends BasePacketHandler {

  private static final String PREFIX = "SKYDREAM_";

  public IslandUiPacketHandler(AubadeCore core) {
    super(core);
  }

  @Override
  public boolean canHandle(String packetId) {
    return packetId != null && packetId.startsWith(PREFIX);
  }

  @Override
  protected void doHandle(Player player, String packetId, List<String> data) {
    String action = packetId.substring(PREFIX.length());
    Map<String, String> params = parseParams(data);
    IslandManagerImpl islandManager = core.getLifecycleManager().getIslandManager();

    switch (action) {
      case "SETTINGS" -> {
        if (!isOpenAction(data)) {
          player.sendMessage("§c未知 UI 动作: " + action);
          return;
        }
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        if (!core.getUiManager()
            .openUi(
                player,
                "team_settings",
                "init",
                Map.of("settings", buildSettingsPayload(island.get())))) {
          player.sendMessage("§c岛屿设置面板当前不可用。");
        }
      }
      case "WARPS_OPEN" ->
          islandManager
              .getIslandByOwner(player.getUniqueId())
              .ifPresent(
                  island -> openUiAndSend(player, "warp_board", "init", buildWarpPayload(island)));
      case "TEAM_INVITE_OPEN" -> {
        if (core.getUiManager() != null && core.getUiManager().openUi(player, "aubade_invite")) {
          return;
        }
        player.sendMessage("§c邀请面板当前不可用。");
      }
      case "TEAM_TRANSFER_OPEN" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        if (!openUiAndSend(player, "team_transfer", "init", buildTransferPayload(island.get()))) {
          player.sendMessage("§c岛主转让面板当前不可用。");
        }
      }
      case "TEAM_TRANSFER_CONFIRM" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        String rawTarget = params.get("target");
        if (rawTarget == null || rawTarget.isBlank()) {
          player.sendMessage("§c请选择要转让的成员。");
          return;
        }
        UUID targetUuid;
        try {
          targetUuid = UUID.fromString(rawTarget.trim());
        } catch (IllegalArgumentException ex) {
          player.sendMessage("§c成员信息无效。");
          return;
        }
        Island sourceIsland = island.get();
        IslandMember targetMember = sourceIsland.getMembers().get(targetUuid);
        if (targetMember == null) {
          player.sendMessage("§c该成员不在你的岛屿中。");
          return;
        }
        if (targetUuid.equals(sourceIsland.getOwner())) {
          player.sendMessage("§c不能把岛主转让给自己。");
          return;
        }
        if (!islandManager.transferIsland(sourceIsland, targetUuid)) {
          player.sendMessage("§c岛主转让失败。");
          return;
        }
        String targetName = resolveMemberName(targetUuid);
        player.sendMessage("§a已将岛主转让给 §e" + targetName + "§a。");
        Player targetPlayer = Bukkit.getPlayer(targetUuid);
        if (targetPlayer != null) {
          targetPlayer.sendMessage("§a你已成为空岛岛主。");
        }
      }
      case "TEAM_RENAME_OPEN" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        if (!openUiAndSend(player, "island_rename", "init", buildRenamePayload(island.get()))) {
          player.sendMessage("§c岛屿改名面板当前不可用。");
        }
      }
      case "TEAM_RENAME_CONFIRM" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        String newName = params.get("name");
        if (newName == null) {
          newName = params.get("value");
        }
        if (newName == null) {
          player.sendMessage("§c请输入新的岛屿名称。");
          return;
        }
        newName = newName.trim();
        if (newName.isEmpty()) {
          player.sendMessage("§c请输入新的岛屿名称。");
          return;
        }
        if (newName.length() > 32) {
          player.sendMessage("§c岛屿名称不能超过 32 个字符。");
          return;
        }
        Island sourceIsland = island.get();
        sourceIsland.setName(newName);
        islandManager.saveIsland(sourceIsland);
        player.sendMessage("§a岛屿名称已修改为 §e" + newName + "§a。");
        if (!openUiAndSend(player, "team_settings", "init", buildSettingsPayload(sourceIsland))) {
          player.sendMessage("§c岛屿设置面板当前不可用。");
        }
      }
      case "WARP_TELEPORT" ->
          islandManager
              .getIslandByOwner(player.getUniqueId())
              .ifPresent(
                  island ->
                      core.homes().go(player, island, false, params.getOrDefault("name", "")));
      case "WARP_CREATE" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        if (!core.getUiManager().openUi(player, "warp_create")) {
          player.sendMessage("§c传送点创建面板当前不可用。");
        }
      }
      case "WARP_CREATE_CONFIRM" -> {
        Optional<Island> island = islandManager.getIslandByOwner(player.getUniqueId());
        if (island.isEmpty()) {
          player.sendMessage("§c你还没有岛屿。");
          return;
        }
        Island sourceIsland = island.get();
        if (!sourceIsland.inProtectionRange(player.getLocation())) {
          player.sendMessage("§c你只能在自己岛屿保护范围内设置传送点。");
          return;
        }
        String warpName = params.get("name");
        if (warpName == null) {
          warpName = params.get("value");
        }
        if (warpName == null) {
          player.sendMessage("§c请输入传送点名称。");
          return;
        }
        warpName = warpName.trim();
        if (warpName.isEmpty()) {
          player.sendMessage("§c请输入传送点名称。");
          return;
        }
        if (warpName.length() > 32) {
          player.sendMessage("§c传送点名称不能超过 32 个字符。");
          return;
        }
        if (IslandWarpHelper.getWarps(sourceIsland).containsKey(warpName)) {
          player.sendMessage("§c传送点名称已存在。");
          return;
        }
        IslandWarpHelper.setWarp(sourceIsland, warpName, player.getLocation());
        islandManager.saveIsland(sourceIsland);
        player.sendMessage("§a传送点 §e" + warpName + " §a已设置在当前位置。");
        if (!openUiAndSend(player, "warp_board", "init", buildWarpPayload(sourceIsland))) {
          player.sendMessage("§c传送点面板当前不可用。");
        }
      }
      case "ISLAND_CREATE" -> {
        if (!player.hasPermission("aubade.player.create")) return;
        String blueprintId = params.getOrDefault("blueprintId", "default");
        core.homes().createAndEnter(player, blueprintId);
      }
      case "ISLAND_HOME" -> {
        core.homes()
            .lookupOwner(
                player, player.getUniqueId(), island -> core.homes().go(player, island, false));
      }
      case "ISLAND_INVITE" -> {
        String targetName = params.get("target");
        if (targetName != null) {
          Player target = Bukkit.getPlayer(targetName);
          if (target != null) {
            islandManager
                .getIslandByOwner(player.getUniqueId())
                .ifPresent(island -> islandManager.invitePlayer(island, target));
          }
        }
      }
      case "ISLAND_INVITE_ACCEPT" -> islandManager.acceptInvite(player);
      case "ISLAND_INVITE_REJECT" -> {
        islandManager.rejectInvite(player.getUniqueId());
        player.sendMessage("§c你已拒绝邀请。");
      }
      case "ISLAND_UNLOCK" -> {
        Optional<Island> opt = islandManager.getIslandByOwner(player.getUniqueId());
        opt.ifPresent(
            island -> {
              island.setLocked(false);
              islandManager.saveIsland(island);
              player.sendMessage("§a岛屿已解锁。");
            });
      }
      default -> player.sendMessage("§c未知 UI 动作: " + action);
    }
  }

  private boolean isOpenAction(List<String> data) {
    return !data.isEmpty() && "open".equalsIgnoreCase(data.get(0));
  }

  private boolean openUiAndSend(
      Player player, String uiId, String packetType, Map<String, Object> payload) {
    return core.getUiManager() != null
        && core.getUiManager().openUi(player, uiId, packetType, payload);
  }

  private Map<String, Object> buildRenamePayload(Island island) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("currentName", island.getName() != null ? island.getName() : "岛屿");
    return payload;
  }

  private Map<String, Object> buildTransferPayload(Island island) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("members", buildMemberList(island));
    return payload;
  }

  private Map<String, Object> buildWarpPayload(Island island) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("warps", buildWarpList(island));
    return payload;
  }

  private List<Map<String, Object>> buildMemberList(Island island) {
    List<Map<String, Object>> members = new ArrayList<>();
    for (Map.Entry<UUID, IslandMember> entry : island.getMembers().entrySet()) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("uuid", entry.getKey().toString());
      row.put("name", resolveMemberName(entry.getKey()));
      row.put("role", entry.getValue().getRole().name());
      members.add(row);
    }
    return members;
  }

  private List<Map<String, Object>> buildWarpList(Island island) {
    List<Map<String, Object>> warps = new ArrayList<>();
    for (Map.Entry<String, org.bukkit.Location> entry :
        IslandWarpHelper.getWarps(island).entrySet()) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("name", entry.getKey());
      row.put("displayName", entry.getKey());
      row.put("public", false);
      warps.add(row);
    }
    return warps;
  }

  private String resolveMemberName(UUID memberId) {
    OfflinePlayer owner = Bukkit.getOfflinePlayer(memberId);
    String name = owner.getName();
    return name != null ? name : memberId.toString();
  }

  private Map<String, Object> buildSettingsPayload(Island island) {
    Map<String, Object> settings = new LinkedHashMap<>();
    Map<String, Object> flags = new LinkedHashMap<>();
    settings.put("locked", island.isLocked());
    island.getFlags().forEach(flags::put);
    settings.put("flags", flags);
    return settings;
  }
}
