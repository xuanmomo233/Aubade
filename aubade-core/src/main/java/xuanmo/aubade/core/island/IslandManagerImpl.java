package xuanmo.aubade.core.island;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.arcartxsuite.api.aubade.island.IslandManager;
import xuanmo.arcartxsuite.api.aubade.island.IslandMember;
import xuanmo.arcartxsuite.api.aubade.island.Role;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.storage.JdbcIslandRepository;
import xuanmo.aubade.core.sync.DisabledIslandSyncService;
import xuanmo.aubade.core.sync.IslandSyncService;

/** 岛屿管理器实现。 */
public class IslandManagerImpl implements IslandManager {

  private final AubadeCore core;
  private final Logger logger;
  private final IslandCache cache;
  private final IslandGrid grid;
  private final JdbcIslandRepository repository;
  private IslandSyncService islandSyncService = DisabledIslandSyncService.INSTANCE;

  private record Invite(UUID island, UUID inviter, long expiresAt) {}

  private final Map<UUID, Invite> pendingInvites = new HashMap<>();

  public IslandManagerImpl(AubadeCore core, IslandGrid grid, JdbcIslandRepository repository) {
    this.core = core;
    this.logger = core.getLogger();
    this.cache = new IslandCache();
    this.grid = grid;
    this.repository = repository;
  }

  @Override
  public Island createIsland(Player player, String gameModeId) {
    return createIsland(player, gameModeId, "default");
  }

  public Island createIsland(Player player, String gameModeId, String blueprintId) {
    if (!"skyblock".equals(gameModeId) || core.homes() == null) {
      player.sendMessage("§c空岛世界池未就绪。");
      return null;
    }
    return core.homes().create(player, blueprintId);
  }

  @Override
  public boolean deleteIsland(Island island) {
    repository.delete(island);
    if (core.homes() != null) {
      core.homes().pool().discard(island);
    }
    grid.unregisterIsland(island);
    cache.remove(island.getUniqueId());
    logger.info("[岛屿] 岛屿已删除: " + island.getUniqueId());
    islandSyncService.publishDelete(island.getUniqueId(), island.getOwner());
    return true;
  }

  @Override
  public Optional<Island> getIslandById(UUID uniqueId) {
    Optional<Island> cached = cache.getById(uniqueId);
    if (cached.isPresent()) {
      return cached;
    }
    Optional<Island> fromDb = repository.findById(uniqueId);
    fromDb.ifPresent(this::adopt);
    return fromDb;
  }

  @Override
  public Optional<Island> getIslandByOwner(UUID owner) {
    Optional<Island> cached = cache.getByOwner(owner);
    if (cached.isPresent()) {
      return cached;
    }
    Optional<Island> fromDb = repository.findByOwner(owner);
    fromDb.ifPresent(this::adopt);
    return fromDb;
  }

  @Override
  public Optional<Island> getIslandAt(Location location) {
    return grid.getIslandAt(location);
  }

  @Override
  public int getIslandCount() {
    return cache.size();
  }

  @Override
  public List<Island> getIslandsInWorld(String worldName) {
    return getCachedIslands().stream()
        .filter(
            i ->
                worldName == null
                    || i.getWorld() != null && i.getWorld().getName().equals(worldName))
        .toList();
  }

  @Override
  public void saveIsland(Island island) {
    try {
      repository.save(island);
    } catch (xuanmo.aubade.core.storage.StorageException failure) {
      repository.findById(island.getUniqueId()).ifPresent(this::adopt);
      throw failure;
    }
    adopt(island);
    publish(island);
  }

  public JdbcIslandRepository repository() {
    return repository;
  }

  public void prepareView(Island island) {
    if (core.homes() != null && core.homes().isLocal(island)) {
      core.homes().pool().attachView(island);
    }
    if (core.getAddonLifecycleManager() != null)
      island.setGameMode(core.getAddonLifecycleManager().getGameMode(StoredIsland.modeId(island)));
  }

  public void publish(Island island) {
    islandSyncService.publishUpsert(island.getUniqueId(), island.getOwner());
  }

  public void forget(Island island) {
    grid.unregisterIsland(island);
    cache.remove(island.getUniqueId());
  }

  public void adopt(Island island) {
    grid.unregisterIsland(island);
    prepareView(island);
    cache.put(island);
    if (core.homes() == null || core.homes().isLocal(island)) grid.registerIsland(island);
  }

  public void loadIndex() {
    var islands = repository.findAll();
    for (Island island : islands) {
      if (!"skyblock".equals(StoredIsland.modeId(island))
          || !"pool".equals(island.getMeta().get("home.backend"))) {
        throw new IllegalStateException("数据源包含旧版空岛，请为动态世界池配置新的数据库。");
      }
      adopt(island);
    }
  }

  public void setIslandSyncService(IslandSyncService islandSyncService) {
    this.islandSyncService =
        islandSyncService != null ? islandSyncService : DisabledIslandSyncService.INSTANCE;
  }

  public void applyRemoteUpsert(UUID islandId, UUID ownerId) {
    if (islandId == null) {
      return;
    }
    invalidateRemoteIsland(islandId, ownerId);
    repository
        .findById(islandId)
        .ifPresent(
            island -> {
              adopt(island);
              if (core.homes() != null) core.homes().evictDenied(island);
            });
  }

  public void applyRemoteDelete(UUID islandId, UUID ownerId) {
    if (islandId == null) {
      return;
    }
    invalidateRemoteIsland(islandId, ownerId);
  }

  public void applyRemoteState(UUID islandId, UUID ownerId, Optional<Island> latest) {
    if (latest.isEmpty()) {
      cache
          .getById(islandId)
          .ifPresent(
              old -> {
                if (core.homes() != null) core.homes().pool().discard(old);
              });
    }
    invalidateRemoteIsland(islandId, ownerId);
    latest.ifPresent(
        island -> {
          adopt(island);
          if (core.homes() != null) core.homes().evictDenied(island);
        });
  }

  private void invalidateRemoteIsland(UUID islandId, UUID ownerId) {
    cache.getById(islandId).ifPresent(grid::unregisterIsland);
    cache.remove(islandId);
    if (ownerId != null) {
      cache.removeByOwner(ownerId);
    }
  }

  public boolean transferIsland(Island island, UUID newOwner) {
    if (island == null || newOwner == null) {
      return false;
    }
    UUID oldOwner = island.getOwner();
    if (oldOwner.equals(newOwner)) {
      return false;
    }
    IslandMember member = island.getMembers().get(newOwner);
    if (island.getBannedPlayers().contains(newOwner)) return false;
    if (member == null || member.getRole() == Role.OWNER) {
      return false;
    }
    cache.remove(island.getUniqueId());
    island.getMembers().put(oldOwner, new IslandMember(oldOwner, Role.MEMBER));
    island.getMembers().put(newOwner, new IslandMember(newOwner, Role.OWNER));
    island.setOwner(newOwner);
    saveIsland(island);
    syncPlayerIslandId(oldOwner, island.getUniqueId());
    syncPlayerIslandId(newOwner, island.getUniqueId());
    cache.put(island);
    return true;
  }

  private void syncPlayerIslandId(UUID playerId, UUID islandId) {
    var playerManager = core.getPlayerManager();
    if (playerManager == null) {
      return;
    }
    playerManager
        .getPlayer(playerId)
        .ifPresent(
            skyPlayer -> {
              skyPlayer.setIslandId(islandId);
              playerManager.savePlayer(skyPlayer);
            });
  }

  @Override
  public boolean invitePlayer(Island island, Player player) {
    return invitePlayer(island, player, island.getOwner());
  }

  public boolean invitePlayer(Island island, Player player, UUID inviter) {
    if (island.getMembers().containsKey(player.getUniqueId())
        || island.getOwner().equals(player.getUniqueId())) {
      player.sendMessage("§e你已经是该家园成员。");
      return false;
    }
    if (!xuanmo.aubade.core.home.HomeService.canManage(island, inviter)
        || island.getBannedPlayers().contains(player.getUniqueId())) return false;
    if (isIslandMemberLimitReached(island)) {
      player.sendMessage("§c该岛屿成员已满，无法发送邀请。");
      return false;
    }
    pendingInvites.put(
        player.getUniqueId(),
        new Invite(island.getUniqueId(), inviter, System.currentTimeMillis() + 30000));
    String ownerName = core.getServer().getOfflinePlayer(island.getOwner()).getName();
    if (ownerName == null) {
      ownerName = "岛主";
    }
    player.sendMessage("§e" + ownerName + " §a邀请你加入岛屿，使用 §e/aubade accept §a接受。");
    return true;
  }

  @Override
  public boolean acceptInvite(Player player) {
    Invite invite = pendingInvites.remove(player.getUniqueId());
    if (invite == null || invite.expiresAt() < System.currentTimeMillis()) {
      player.sendMessage("§c你没有待处理的邀请。");
      return false;
    }
    Optional<Island> opt = repository.findById(invite.island());
    if (opt.isEmpty()) {
      player.sendMessage("§c邀请已失效（岛屿不存在）。");
      return false;
    }
    Island island = opt.get();
    if (island.getMembers().containsKey(player.getUniqueId())) {
      player.sendMessage("§e你已经是该家园成员。");
      return false;
    }
    if (island.getBannedPlayers().contains(player.getUniqueId())
        || !xuanmo.aubade.core.home.HomeService.canManage(island, invite.inviter())) {
      player.sendMessage("§c邀请已失效或你已被封禁。");
      return false;
    }
    if (isIslandMemberLimitReached(island)
        && !island.getMembers().containsKey(player.getUniqueId())) {
      player.sendMessage("§c该岛屿成员已满，无法加入。");
      return false;
    }
    island
        .getMembers()
        .put(player.getUniqueId(), new IslandMember(player.getUniqueId(), Role.MEMBER));
    saveIsland(island);
    player.sendMessage("§a你已加入岛屿！");
    return true;
  }

  public void rejectInvite(UUID player) {
    pendingInvites.remove(player);
  }

  @Override
  public boolean kickMember(Island island, UUID player) {
    if (island.getOwner().equals(player)) {
      return false; // 不能踢岛主
    }
    island.getMembers().remove(player);
    saveIsland(island);
    return true;
  }

  public IslandCache getCache() {
    return cache;
  }

  public IslandGrid getGrid() {
    return grid;
  }

  public List<Island> getCachedIslands() {
    return List.copyOf(cache.values());
  }

  private boolean isIslandMemberLimitReached(Island island) {
    int limit = getIslandMemberLimit(island);
    return limit > 0 && island.getMembers().size() >= limit;
  }

  private int getIslandMemberLimit(Island island) {
    String raw = island.getMeta().get("member_limit");
    if (raw == null || raw.isBlank()) {
      return Integer.MAX_VALUE;
    }
    try {
      int limit = Integer.parseInt(raw.trim());
      return limit > 0 ? limit : Integer.MAX_VALUE;
    } catch (NumberFormatException ex) {
      return Integer.MAX_VALUE;
    }
  }
}
