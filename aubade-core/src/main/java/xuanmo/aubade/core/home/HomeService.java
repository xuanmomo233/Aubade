package xuanmo.aubade.core.home;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.scheduler.BukkitTask;
import xuanmo.arcartxsuite.api.aubade.island.*;
import xuanmo.arcartxsuite.api.currency.CurrencyBridgeAPI;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.blueprint.Blueprint;
import xuanmo.aubade.core.blueprint.BlueprintPaster;
import xuanmo.aubade.core.blueprint.BlueprintRegistry;
import xuanmo.aubade.core.features.blueprint.BlueprintGeneratorAddon;
import xuanmo.aubade.core.island.StoredIsland;
import xuanmo.aubade.core.storage.*;
import xuanmo.aubade.core.world.pool.*;

/** Shared home actions for commands and ArcartX UI. All entry paths recheck access. */
public final class HomeService implements Listener, AutoCloseable {
  private final AubadeCore core;
  private volatile HomeConfiguration config;
  private final IslandPool pool;
  private final HomeTemplates templates;
  private final JdbcIslandRepository repository;
  private final PendingTravelRepository pending;
  private final ExecutorService database =
      Executors.newSingleThreadExecutor(
          r -> {
            var t = new Thread(r, "Aubade-home-database");
            t.setDaemon(true);
            return t;
          });
  private final Set<UUID> busy = new HashSet<>();
  private final Map<UUID, BukkitTask> warmups = new HashMap<>();
  private final Map<UUID, CompletableFuture<Boolean>> travelling = new HashMap<>();
  private final Map<UUID, Long> cooldowns = new HashMap<>();
  private boolean closed;
  private volatile boolean closing;
  private final java.util.concurrent.atomic.AtomicInteger inFlight =
      new java.util.concurrent.atomic.AtomicInteger();
  private final BlockingQueue<Runnable> completions = new LinkedBlockingQueue<>();
  private boolean catchingUp;
  private int catchUpCursor;

  private record ReturnPoint(UUID island, Location external) {}

  private final Map<UUID, ReturnPoint> returnPoints = new HashMap<>();
  private final Set<UUID> returning = new HashSet<>();

  public HomeService(AubadeCore core, HomeConfiguration config) {
    this(core, config, core.getServer().getWorldContainer().toPath());
  }

  public HomeService(AubadeCore core, HomeConfiguration config, java.nio.file.Path worldsRoot) {
    this.core = core;
    this.config = config;
    pool = new IslandPool(core, config, worldsRoot);
    templates = new HomeTemplates(core);
    repository = core.getIslandManager().repository();
    pending =
        new PendingTravelRepository(
            core.getStorageManager().getDataSource(), core.getStorageManager().prefix());
  }

  public HomeConfiguration config() {
    return config;
  }

  public int pendingOperations() {
    return inFlight.get();
  }

  public boolean isClosing() {
    return closing || closed;
  }

  public void reload(HomeConfiguration next) {
    if (!config.worldPrefix().equals(next.worldPrefix())
        || config.slotsPerWorld() != next.slotsPerWorld()
        || config.slotSize() != next.slotSize()
        || config.simulationDistance() != next.simulationDistance()
        || config.maxWorlds() != next.maxWorlds()
        || config.unloadSeconds() != next.unloadSeconds()
        || config.sweepSeconds() != next.sweepSeconds()
        || config.crossServer() != next.crossServer()
        || !config.serverName().equals(next.serverName()))
      throw new IllegalArgumentException("世界池或跨服设置变更需要完整重载 Aubade 模块");
    for (Island island : core.getIslandManager().getCachedIslands())
      if (pooled(island)
          && (number(island, "home.tier", 0) >= next.tiers().size()
              || island.getProtectionRange()
                  > next.slotSize() / 2 - next.simulationDistance() * 16))
        throw new IllegalArgumentException("新配置不能容纳现有空岛档位");
    config = next;
  }

  public IslandPool pool() {
    return pool;
  }

  public HomeTemplates templates() {
    return templates;
  }

  private <T> void runBackground(
      Supplier<T> operation, Consumer<T> completion, org.bukkit.command.CommandSender sender) {
    if (closed || closing) {
      sender.sendMessage("§e空岛服务正在关闭。");
      return;
    }
    inFlight.incrementAndGet();
    CompletableFuture.supplyAsync(operation, database)
        .whenComplete(
            (value, error) ->
                completions.add(
                    () -> {
                      try {
                        if (error != null) {
                          core.getLogger().warning("后台任务失败: " + error);
                          sender.sendMessage("§c后台任务失败，请检查服务端日志。");
                        } else completion.accept(value);
                      } finally {
                        inFlight.decrementAndGet();
                      }
                    }));
  }

  public void start() throws IOException {
    if (config.crossServer() && !core.getStorageManager().getDescriptor().isMysql())
      throw new IllegalArgumentException("跨服空岛必须使用共享 MySQL");
    pool.start();
    core.registerListener(this);
    core.registerListener(new PoolProtectionListener(core, this));
    core.repeat(
        () -> {
          Runnable completion;
          while ((completion = completions.poll()) != null) completion.run();
        },
        1,
        1);
    core.repeat(this::catchUp, 20, 20);
    if (config.crossServer())
      core.getServer().getMessenger().registerOutgoingPluginChannel(core.plugin(), "BungeeCord");
    if (config.crossServer()) claimLocalArchives();
  }

  private void claimLocalArchives() {
    List<UUID> candidates =
        core.getIslandManager().getCachedIslands().stream()
            .filter(HomeService::pooled)
            .filter(i -> i.getMeta().getOrDefault("home.server", "").isBlank())
            .map(Island::getUniqueId)
            .filter(pool.archives()::exists)
            .toList();
    if (candidates.isEmpty()) return;
    runBackground(
        () -> {
          List<Island> claimed = new ArrayList<>();
          for (UUID id : candidates) {
            if (isClosing()) break;
            try {
              pool.archives().manifest(id);
            } catch (IOException e) {
              throw new java.io.UncheckedIOException(e);
            }
            var latest = repository.findById(id);
            if (latest.isEmpty()
                || !latest.get().getMeta().getOrDefault("home.server", "").isBlank()) continue;
            Island island = latest.get();
            island.getMeta().put("home.server", config.serverName());
            try {
              repository.save(island);
              claimed.add(island);
            } catch (StorageException e) {
              var concurrent = repository.findById(id);
              if (concurrent.isPresent()
                  && !concurrent.get().getMeta().getOrDefault("home.server", "").isBlank())
                continue;
              throw e;
            }
          }
          return claimed;
        },
        claimed -> {
          for (Island island : claimed) {
            core.getIslandManager().adopt(island);
            core.getIslandManager().publish(island);
          }
          core.getLogger().info("已根据本机完整归档登记 " + claimed.size() + " 个空岛的归属服");
        },
        core.getServer().getConsoleSender());
  }

  public static boolean pooled(Island island) {
    return "pool".equals(island.getMeta().get("home.backend"));
  }

  public CompletionStage<Boolean> synchronize(UUID islandId, UUID ownerId) {
    if (closed || closing || inFlight.get() >= 256) return CompletableFuture.completedFuture(false);
    var result = new CompletableFuture<Boolean>();
    inFlight.incrementAndGet();
    CompletableFuture.supplyAsync(() -> repository.findById(islandId), database)
        .whenComplete(
            (island, error) ->
                completions.add(
                    () -> {
                      try {
                        if (error != null) {
                          result.complete(false);
                          return;
                        }
                        core.getIslandManager().applyRemoteState(islandId, ownerId, island);
                        result.complete(true);
                      } catch (Exception e) {
                        core.getLogger().warning("跨服空岛状态刷新失败: " + e);
                        result.complete(false);
                      } finally {
                        inFlight.decrementAndGet();
                      }
                    }));
    return result;
  }

  private void catchUp() {
    if (!config.crossServer() || closed || closing || catchingUp) return;
    Set<UUID> active = new TreeSet<>(pool.activeIslands());
    for (Player player : core.getServer().getOnlinePlayers())
      core.getIslandManager()
          .getIslandAt(player.getLocation())
          .ifPresent(i -> active.add(i.getUniqueId()));
    if (active.isEmpty()) return;
    List<UUID> all = List.copyOf(active), batch = new ArrayList<>();
    for (int i = 0; i < Math.min(64, all.size()); i++)
      batch.add(all.get((catchUpCursor + i) % all.size()));
    catchUpCursor = (catchUpCursor + batch.size()) % all.size();
    catchingUp = true;
    CompletableFuture.allOf(
            batch.stream()
                .map(id -> synchronize(id, null).toCompletableFuture())
                .toArray(CompletableFuture[]::new))
        .whenComplete((value, error) -> catchingUp = false);
  }

  public boolean isLocal(Island island) {
    String node = island.getMeta().getOrDefault("home.server", "");
    return !config.crossServer() || (!node.isBlank() && node.equals(config.serverName()));
  }

  public static boolean canVisit(Island island, UUID player) {
    if (island.getBannedPlayers().contains(player)) return false;
    return island.getOwner().equals(player)
        || (island.getMembers().containsKey(player)
            && island.getMembers().get(player).getRole().getPriority() >= Role.MEMBER.getPriority())
        || island.getTrustedPlayers().contains(player)
        || !island.isLocked();
  }

  public static boolean canManage(Island island, UUID player) {
    if (island.getBannedPlayers().contains(player)) return false;
    var member = island.getMembers().get(player);
    return island.getOwner().equals(player) || (member != null && member.canManage());
  }

  public static double number(Island island, String key, double fallback) {
    try {
      double n = Double.parseDouble(island.getMeta().get(key));
      return Double.isFinite(n) ? n : fallback;
    } catch (RuntimeException e) {
      return fallback;
    }
  }

  public void lookupOwner(Player player, UUID owner, Consumer<Island> action) {
    async(
        () -> repository.findByOwner(owner),
        result -> {
          if (result.isEmpty()) {
            player.sendMessage("§c该玩家还没有空岛。");
            return;
          }
          Island island = result.get();
          core.getIslandManager().prepareView(island);
          action.accept(island);
        },
        player);
  }

  public void lookupId(Player player, UUID id, Consumer<Island> action) {
    async(
        () -> repository.findById(id),
        result -> {
          if (result.isPresent()) {
            core.getIslandManager().prepareView(result.get());
            action.accept(result.get());
          }
        },
        player);
  }

  public void panel(Player player) {
    async(
        () -> repository.findByOwner(player.getUniqueId()),
        result -> {
          if (result.isEmpty()) {
            choose(player, 0);
            return;
          }
          Island island = result.get();
          core.getIslandManager().adopt(island);
          int tier = (int) number(island, "home.tier", 0);
          Map<String, Object> payload =
              Map.of(
                  "name",
                  Objects.toString(island.getName(), "空岛"),
                  "public",
                  !island.isLocked(),
                  "radius",
                  island.getProtectionRange(),
                  "tier",
                  config.tier(tier).name(),
                  "upgradePrice",
                  tier + 1 >= config.tiers().size()
                      ? "已满级"
                      : Double.toString(config.tier(tier + 1).price()),
                  "currency",
                  config.currency());
          if (!core.getUiManager().openUi(player, "aubade_home_panel", "init", payload))
            player.sendMessage(
                "§a"
                    + island.getName()
                    + " §7档位 "
                    + config.tier(tier).name()
                    + "，半径 "
                    + island.getProtectionRange()
                    + "，"
                    + (island.isLocked() ? "私密" : "公开"));
        },
        player);
  }

  private BlueprintRegistry blueprintRegistry() {
    var addon = core.getAddonLifecycleManager().getExtension("blueprint_generator");
    return addon instanceof BlueprintGeneratorAddon generator ? generator.getRegistry() : null;
  }

  public List<String> blueprintIds() {
    return blueprintChoices().stream().map(row -> (String) row.get("id")).toList();
  }

  private List<Map<String, Object>> blueprintChoices() {
    List<Map<String, Object>> choices = new ArrayList<>();
    var registry = blueprintRegistry();
    if (registry != null) {
      registry.getAllBlueprints().stream()
          .sorted(Comparator.comparing(Blueprint::getId))
          .forEach(
              blueprint ->
                  choices.add(Map.of("id", blueprint.getId(), "name", blueprint.getName())));
    }
    for (String template : templates.list()) {
      if (templates.available(template)) {
        choices.add(Map.of("id", "schem:" + template, "name", template));
      }
    }
    return choices;
  }

  public boolean choose(Player player, int page) {
    if (!player.hasPermission("aubade.player.create")) return false;
    var choices = blueprintChoices();
    int pages = Math.max(1, (choices.size() + 9) / 10),
        current = Math.max(0, Math.min(page, pages - 1));
    Map<String, Object> rows = new LinkedHashMap<>();
    int index = 0;
    for (var row : choices.stream().skip(current * 10L).limit(10).toList())
      rows.put(Integer.toString(index++), row);
    return core.getUiManager()
        .openUi(
            player,
            "aubade_create",
            "init",
            Map.of(
                "rows",
                rows,
                "page",
                current,
                "pages",
                pages,
                "price",
                config.createPrice(),
                "currency",
                config.currency()));
  }

  public void members(Player player, Island island) {
    members(player, island, 0);
  }

  public void members(Player player, Island island, int page) {
    if (!canManage(island, player.getUniqueId())
        && !island.getMembers().containsKey(player.getUniqueId())) return;
    Map<String, Object> rows = new LinkedHashMap<>();
    int index = 0;
    int pages = Math.max(1, (island.getMembers().size() + 9) / 10),
        current = Math.max(0, Math.min(page, pages - 1));
    for (var member :
        island.getMembers().values().stream()
            .sorted(Comparator.comparing(IslandMember::getPlayerUUID))
            .skip(current * 10L)
            .limit(10)
            .toList()) {
      var profile = core.getServer().getOfflinePlayer(member.getPlayerUUID());
      rows.put(
          Integer.toString(index++),
          Map.of(
              "id",
              member.getPlayerUUID().toString(),
              "name",
              Objects.toString(
                  profile.getName(), member.getPlayerUUID().toString().substring(0, 8)),
              "role",
              member.getRole().getDisplayName(),
              "operator",
              member.getRole() == Role.SUB_OWNER,
              "canKick",
              canManage(island, player.getUniqueId())
                  && !member.getPlayerUUID().equals(island.getOwner())
                  && (island.getOwner().equals(player.getUniqueId())
                      || member.getRole() != Role.SUB_OWNER),
              "canChange",
              island.getOwner().equals(player.getUniqueId())
                  && !member.getPlayerUUID().equals(island.getOwner())));
    }
    boolean opened =
        core.getUiManager()
            .openUi(
                player,
                "aubade_home_members",
                "init",
                Map.of(
                    "rows",
                    rows,
                    "owner",
                    island.getOwner().equals(player.getUniqueId()),
                    "page",
                    current,
                    "pages",
                    pages));
    if (!opened)
      rows.values()
          .forEach(
              value -> {
                Map<?, ?> entry = (Map<?, ?>) value;
                player.sendMessage("§e" + entry.get("name") + " §7" + entry.get("role"));
              });
  }

  public void evictDenied(Island island) {
    if (island.getWorld() == null) return;
    World fallback =
        core.getServer().getWorlds().stream()
            .filter(w -> !pool.isPoolWorld(w))
            .findFirst()
            .orElse(null);
    if (fallback == null) return;
    for (Player visitor : List.copyOf(island.getWorld().getPlayers()))
      if (!canVisit(island, visitor.getUniqueId())
          && !visitor.hasPermission("aubade.admin.bypass")
          && core.getIslandManager().getGrid().contains(island, visitor.getLocation()))
        visitor.teleport(fallback.getSpawnLocation());
  }

  public Island create(Player player, String blueprintId) {
    if (isClosing() || !player.hasPermission("aubade.player.create")) return null;
    var registry = blueprintRegistry();
    boolean schematic = blueprintId.startsWith("schem:");
    String template = schematic ? blueprintId.substring("schem:".length()) : blueprintId;
    Blueprint blueprint = schematic || registry == null ? null : registry.getBlueprint(template);
    if (schematic
        ? !templates.list().contains(template) || !templates.available(template)
        : blueprint == null) {
      player.sendMessage("§c找不到可用的空岛蓝图或模板。");
      return null;
    }

    UUID owner = player.getUniqueId();
    if (!busy.add(owner)) return null;
    double price = config.createPrice();
    boolean charged = false;
    Island island = null;
    try {
      if (repository.findByOwner(owner).isPresent()) {
        player.sendMessage("§c你已经拥有一个空岛。");
        return null;
      }
      if (!charge(player, price)) return null;
      charged = true;
      var mode = core.getAddonLifecycleManager().getGameMode("skyblock");
      island =
          new StoredIsland(
              UUID.randomUUID(),
              owner,
              null,
              config.tier(0).radius(),
              config.tier(config.tiers().size() - 1).radius(),
              null,
              mode,
              "skyblock",
              "",
              System.currentTimeMillis());
      island.setName(player.getName() + "的空岛");
      island.setDescription("");
      island.setLocked(true);
      island.getMembers().put(owner, new IslandMember(owner, Role.OWNER));
      island
          .getMeta()
          .putAll(
              Map.of(
                  "home.backend",
                  "pool",
                  "home.server",
                  config.serverName(),
                  "home.tier",
                  "0",
                  "home.template",
                  blueprintId));

      Island created = island;
      pool.create(
          created,
          placement -> {
            Location origin = created.getCenter();
            Location spawn;
            if (schematic) {
              templates.paste(
                  template,
                  created.getWorld(),
                  pool.region(placement, created.getProtectionRange()));
              spawn = findTemplateSpawn(origin, created.getProtectionRange());
            } else {
              Location anchor = origin.clone();
              anchor.setY(128);
              var paster = new BlueprintPaster(core);
              paster.validate(blueprint, anchor, created.getProtectionRange());
              paster.pasteSync(blueprint, anchor);
              spawn = findBlueprintSpawn(blueprint, anchor);
            }
            if (spawn == null) throw new IOException("所选蓝图或模板没有安全出生点");
            storeSpawn(created, spawn);
            created.getWorld().save();
          });
      repository.save(created);
    } catch (Exception error) {
      if (island != null && pool.placement(island.getUniqueId()).isPresent()) {
        try {
          pool.discard(island);
        } catch (RuntimeException cleanupError) {
          error.addSuppressed(cleanupError);
        }
      }
      if (charged) refund(player, price);
      core.getLogger().log(java.util.logging.Level.WARNING, "空岛创建失败", error);
      player.sendMessage("§c空岛创建失败: " + error.getMessage());
      return null;
    } finally {
      busy.remove(owner);
    }
    core.getIslandManager().adopt(island);
    core.getIslandManager().publish(island);
    return island;
  }

  public void createAndEnter(Player player, String blueprintId) {
    Island island = core.getIslandManager().createIsland(player, "skyblock", blueprintId);
    if (island == null) return;
    player.sendMessage("§a空岛创建成功。");
    go(player, island, true);
    if (core.getUiManager() != null) core.getUiManager().closeUi(player, "aubade_create");
  }

  private Location findBlueprintSpawn(Blueprint blueprint, Location anchor) {
    return blueprint.getBlocks().stream()
        .filter(entry -> entry.material().isSolid())
        .sorted(
            Comparator.comparingInt(Blueprint.BlockEntry::y)
                .thenComparingInt(entry -> Math.abs(entry.x()) + Math.abs(entry.z())))
        .map(entry -> anchor.clone().add(entry.x() + 0.5, entry.y() + 1, entry.z() + 0.5))
        .filter(this::safe)
        .findFirst()
        .orElse(null);
  }

  private Location findTemplateSpawn(Location origin, int radius) {
    int limit = Math.min(4, radius - 1);
    for (int distance = 0; distance <= limit; distance++) {
      for (int x = -distance; x <= distance; x++) {
        for (int z = -distance; z <= distance; z++) {
          if (Math.max(Math.abs(x), Math.abs(z)) != distance) continue;
          Location spawn = origin.clone().add(x + 0.5, 0, z + 0.5);
          spawn.setY(spawn.getWorld().getHighestBlockYAt(spawn) + 1);
          if (safe(spawn)) return spawn;
        }
      }
    }
    return null;
  }

  private void storeSpawn(Island island, Location spawn) {
    Location origin = island.getCenter();
    island
        .getMeta()
        .putAll(
            Map.of(
                "home.spawn.x", Double.toString(spawn.getX() - origin.getX()),
                "home.spawn.y", Double.toString(spawn.getY()),
                "home.spawn.z", Double.toString(spawn.getZ() - origin.getZ()),
                "home.spawn.yaw", Float.toString(spawn.getYaw()),
                "home.spawn.pitch", Float.toString(spawn.getPitch())));
  }

  public CompletableFuture<Boolean> go(Player player, Island island, boolean skipWarmup) {
    return go(player, island, skipWarmup, "");
  }

  public CompletableFuture<Boolean> go(
      Player player, Island island, boolean skipWarmup, String warp) {
    UUID playerId = player.getUniqueId();
    boolean rememberReturn = !returning.contains(playerId);
    if (closed
        || closing
        || !player.isOnline()
        || !player.hasPermission("aubade.player")
        || !canVisit(island, playerId) && !player.hasPermission("aubade.admin.bypass")) {
      player.sendMessage("§c该空岛未公开或你已被封禁。");
      return CompletableFuture.completedFuture(false);
    }
    long remaining = cooldowns.getOrDefault(playerId, 0L) - System.currentTimeMillis();
    if (!skipWarmup && remaining > 0) {
      player.sendMessage("§e传送冷却中，还需 " + (remaining / 1000 + 1) + " 秒。");
      return CompletableFuture.completedFuture(false);
    }
    cancelTravel(playerId);
    CompletableFuture<Boolean> result = new CompletableFuture<>();
    travelling.put(playerId, result);
    Runnable proceed =
        () -> {
          if (travelling.get(playerId) != result) return;
          warmups.remove(playerId);
          if (closed || !player.isOnline()) {
            finish(playerId, false);
            return;
          }
          // Fetch again after warmup; invitations, bans and visibility may have changed.
          async(
              () -> repository.findById(island.getUniqueId()),
              latest -> {
                if (travelling.get(playerId) != result || closing) return;
                if (latest.isEmpty()
                    || !canVisit(latest.get(), playerId)
                        && !player.hasPermission("aubade.admin.bypass")) {
                  player.sendMessage("§c空岛访问权限已改变。");
                  finish(playerId, false);
                  return;
                }
                Island target = latest.get();
                core.getIslandManager().adopt(target);
                if (config.crossServer() && !isLocal(target)) {
                  String server = target.getMeta().getOrDefault("home.server", "");
                  if (server.isBlank()) {
                    player.sendMessage("§c空岛归属服尚未登记。");
                    finish(playerId, false);
                    return;
                  }
                  async(
                      () -> {
                        pending.put(playerId, target.getUniqueId(), server, warp);
                        return true;
                      },
                      saved -> {
                        if (travelling.get(playerId) != result || !player.isOnline()) return;
                        try {
                          var bytes = new ByteArrayOutputStream();
                          var out = new DataOutputStream(bytes);
                          out.writeUTF("Connect");
                          out.writeUTF(server);
                          player.sendPluginMessage(
                              core.plugin(), "BungeeCord", bytes.toByteArray());
                          finish(playerId, true);
                        } catch (IOException e) {
                          finish(playerId, false);
                        }
                      },
                      player,
                      () -> finish(playerId, false));
                  return;
                }
                try {
                  Location destination;
                  if (warp.isBlank()) {
                    destination = destination(target);
                  } else {
                    pool.ensureParked(target);
                    var location =
                        xuanmo.aubade.core.warp.IslandWarpHelper.getWarps(target).get(warp);
                    if (location == null
                        || !core.getIslandManager().getGrid().contains(target, location)
                        || !safe(location)) throw new IOException("传送点不存在或不安全");
                    destination = location;
                  }
                  Location previous = player.getLocation().clone();
                  UUID previousIsland =
                      core.getIslandManager()
                          .getIslandAt(previous)
                          .map(Island::getUniqueId)
                          .orElse(null);
                  boolean success = player.isOnline() && player.teleport(destination);
                  if (success
                      && rememberReturn
                      && !target.getOwner().equals(playerId)
                      && !returnPoints.containsKey(playerId))
                    returnPoints.put(
                        playerId,
                        new ReturnPoint(previousIsland, previousIsland == null ? previous : null));
                  if (success && !skipWarmup)
                    cooldowns.put(
                        playerId, System.currentTimeMillis() + config.cooldownSeconds() * 1000L);
                  finish(playerId, success);
                } catch (Exception e) {
                  player.sendMessage("§c无法进入空岛: " + e.getMessage());
                  finish(playerId, false);
                }
              },
              player,
              () -> finish(playerId, false));
        };
    if (skipWarmup || config.warmupSeconds() == 0) proceed.run();
    else {
      player.sendMessage("§7" + config.warmupSeconds() + " 秒后传送，移动或受伤会打断。");
      warmups.put(
          playerId,
          core.getServer()
              .getScheduler()
              .runTaskLater(core.plugin(), proceed, config.warmupSeconds() * 20L));
    }
    return result;
  }

  public Location destination(Island island) throws IOException {
    pool.ensureParked(island);
    Location origin = island.getCenter();
    if (origin == null || origin.getWorld() == null) throw new IOException("目标世界未加载");
    double x = number(island, "home.spawn.x", 0.5), z = number(island, "home.spawn.z", 0.5);
    if (Math.abs(x) >= island.getProtectionRange() || Math.abs(z) >= island.getProtectionRange())
      throw new IOException("出生点超出可用范围");
    Location target =
        new Location(
            origin.getWorld(),
            origin.getX() + x,
            number(island, "home.spawn.y", origin.getY() + 1),
            origin.getZ() + z,
            (float) number(island, "home.spawn.yaw", 0),
            (float) number(island, "home.spawn.pitch", 0));
    if (!safe(target)) throw new IOException("出生点不安全，请管理员设置安全出生点");
    return target;
  }

  private boolean safe(Location loc) {
    if (loc.getY() <= loc.getWorld().getMinHeight()
        || loc.getY() + 1 >= loc.getWorld().getMaxHeight()) return false;
    return loc.clone().subtract(0, 1, 0).getBlock().getType().isSolid()
        && loc.getBlock().isPassable()
        && loc.clone().add(0, 1, 0).getBlock().isPassable();
  }

  public void setSpawn(Player player, Island island) {
    if (!canManage(island, player.getUniqueId()) || !isLocal(island)) {
      player.sendMessage("§c无权设置此空岛出生点。");
      return;
    }
    Location at = player.getLocation(), origin = island.getCenter();
    if (origin == null
        || origin.getWorld() != at.getWorld()
        || !core.getIslandManager().getGrid().contains(island, at)
        || !safe(at)) {
      player.sendMessage("§c请站在空岛可用范围内的安全位置。");
      return;
    }
    storeSpawn(island, at);
    save(island, player, () -> player.sendMessage("§a出生点已保存。"), () -> {});
  }

  public void visibility(Player player, Island island, boolean visible) {
    if (!canManage(island, player.getUniqueId())) {
      player.sendMessage("§c无管理权限。");
      return;
    }
    island.setLocked(!visible);
    save(
        island,
        player,
        () -> {
          evictDenied(island);
          player.sendMessage(visible ? "§a空岛已公开。" : "§a空岛已设为私密。");
          if (island.getOwner().equals(player.getUniqueId()) && core.getUiManager() != null)
            core.getUiManager()
                .sendPacket(player, "aubade_home_panel", "update", Map.of("public", visible));
        },
        () -> {});
  }

  public void upgrade(Player player, Island island) {
    if (!island.getOwner().equals(player.getUniqueId())) {
      player.sendMessage("§c只有空岛主人可以升级空岛档位。");
      return;
    }
    if (!busy.add(island.getUniqueId())) return;
    int level = (int) number(island, "home.tier", 0);
    if (level + 1 >= config.tiers().size()) {
      busy.remove(island.getUniqueId());
      player.sendMessage("§e空岛已达到最高档位。");
      return;
    }
    var next = config.tier(level + 1);
    if (next.radius() <= island.getProtectionRange()) {
      busy.remove(island.getUniqueId());
      player.sendMessage("§c下一档半径必须大于当前范围，请检查扩建配置。");
      return;
    }
    if (!charge(player, next.price())) {
      busy.remove(island.getUniqueId());
      return;
    }
    int radius = island.getProtectionRange();
    island.setProtectionRange(next.radius());
    island.getMeta().put("home.tier", Integer.toString(level + 1));
    save(
        island,
        player,
        () -> {
          busy.remove(island.getUniqueId());
          player.sendMessage("§a空岛已升级为 " + next.name());
          if (!closing) panel(player);
        },
        () -> {
          island.setProtectionRange(radius);
          island.getMeta().put("home.tier", Integer.toString(level));
          busy.remove(island.getUniqueId());
          refund(player, next.price());
        });
  }

  public void list(Player player, int page) {
    UUID viewer = player.getUniqueId();
    async(
        () -> repository.publicPage(viewer, page, 10),
        result -> {
          Map<String, Object> rows = new LinkedHashMap<>();
          int index = 0;
          for (var island : result.rows())
            rows.put(
                Integer.toString(index++),
                Map.of(
                    "id",
                    island.id().toString(),
                    "name",
                    Objects.toString(island.name(), "未命名"),
                    "radius",
                    island.radius()));
          if (!core.getUiManager()
              .openUi(
                  player,
                  "aubade_home_list",
                  "init",
                  Map.of("rows", rows, "page", result.page(), "pages", result.pages()))) {
            player.sendMessage("§a公开空岛 " + (result.page() + 1) + "/" + result.pages());
            result.rows().forEach(i -> player.sendMessage("§e" + i.name() + " §7" + i.owner()));
          }
        },
        player);
  }

  public void visitById(Player player, UUID id) {
    async(
        () -> repository.findById(id),
        island -> {
          if (island.isPresent()) go(player, island.get(), false);
        },
        player);
  }

  public boolean leaveVisit(Player player) {
    ReturnPoint point = returnPoints.remove(player.getUniqueId());
    if (point == null) return false;
    if (point.island() != null) {
      lookupId(
          player,
          point.island(),
          island -> {
            returning.add(player.getUniqueId());
            try {
              go(player, island, true)
                  .thenAccept(
                      success -> {
                        if (!success) fallback(player);
                      });
            } finally {
              returning.remove(player.getUniqueId());
            }
          });
    } else {
      Location old = point.external();
      World world = old != null ? core.getServer().getWorld(old.getWorld().getName()) : null;
      if (world != null) {
        old.setWorld(world);
        if (safe(old)) {
          player.teleport(old);
          return true;
        }
      }
      fallback(player);
    }
    return true;
  }

  private void fallback(Player player) {
    Location spawn = core.getCoreConfig().getGlobalSpawn();
    if (spawn == null || pool.isPoolWorld(spawn.getWorld()))
      spawn =
          core.getServer().getWorlds().stream()
              .filter(w -> !pool.isPoolWorld(w))
              .findFirst()
              .map(World::getSpawnLocation)
              .orElse(null);
    if (spawn != null) player.teleport(spawn);
  }

  public void save(Island island, Player player, Runnable success, Runnable failed) {
    Island snapshot = JdbcIslandRepository.snapshot(island);
    async(
        () -> {
          repository.save(snapshot);
          return true;
        },
        ignored -> {
          island
              .getMeta()
              .put("storage.revision", Long.toString(JdbcIslandRepository.revision(snapshot)));
          island.getMeta().put("storage.persisted", "true");
          core.getIslandManager().adopt(island);
          core.getIslandManager().publish(island);
          success.run();
        },
        player,
        failed);
  }

  private CurrencyBridgeAPI.CurrencyBridge currency() {
    return core.currencyManager() != null ? core.currencyManager().bridge(config.currency()) : null;
  }

  private boolean charge(Player player, double amount) {
    if (amount == 0) return true;
    var bridge = currency();
    if (bridge == null || !bridge.available()) {
      player.sendMessage("§c空岛货币不可用: " + config.currency());
      return false;
    }
    var result = bridge.withdraw(player, BigDecimal.valueOf(amount));
    if (!result.success()) player.sendMessage("§c扣款失败: " + result.message());
    return result.success();
  }

  private void refund(Player player, double amount) {
    if (amount <= 0) return;
    var bridge = currency();
    if (bridge == null
        || !bridge.available()
        || !bridge.deposit(player, BigDecimal.valueOf(amount)).success())
      core.getLogger().severe("空岛退款失败，请人工核对玩家 " + player.getUniqueId() + " 金额 " + amount);
  }

  private <T> void async(Supplier<T> action, Consumer<T> success, Player player) {
    async(action, success, player, () -> {});
  }

  private <T> void async(Supplier<T> action, Consumer<T> success, Player player, Runnable failure) {
    if (closed) {
      failure.run();
      return;
    }
    if (inFlight.get() >= 256) {
      player.sendMessage("§e空岛操作繁忙，请稍后重试。");
      failure.run();
      return;
    }
    inFlight.incrementAndGet();
    CompletableFuture.supplyAsync(action, database)
        .whenComplete(
            (value, error) ->
                completions.add(
                    () -> {
                      try {
                        if (error != null) {
                          core.getLogger().warning("空岛操作失败: " + error);
                          if (player.isOnline())
                            player.sendMessage(
                                "§c操作失败: "
                                    + Objects.toString(
                                        error.getCause() != null
                                            ? error.getCause().getMessage()
                                            : error.getMessage(),
                                        "存储异常"));
                          failure.run();
                        } else {
                          try {
                            success.accept(value);
                          } catch (Exception callbackError) {
                            core.getLogger().warning("空岛动作失败: " + callbackError);
                            if (player.isOnline())
                              player.sendMessage(
                                  "§c" + Objects.toString(callbackError.getMessage(), "操作未完成"));
                          }
                        }
                      } finally {
                        inFlight.decrementAndGet();
                      }
                    }));
  }

  private void finish(UUID player, boolean success) {
    var result = travelling.remove(player);
    if (result != null) result.complete(success);
  }

  private void cancelTravel(UUID player) {
    var task = warmups.remove(player);
    if (task != null) task.cancel();
    finish(player, false);
  }

  @EventHandler
  public void move(PlayerMoveEvent e) {
    if (e instanceof PlayerTeleportEvent) return;
    if (config.interruptOnMove()
        && e.getTo() != null
        && (e.getFrom().getBlockX() != e.getTo().getBlockX()
            || e.getFrom().getBlockY() != e.getTo().getBlockY()
            || e.getFrom().getBlockZ() != e.getTo().getBlockZ()))
      cancelTravel(e.getPlayer().getUniqueId());
  }

  @EventHandler(ignoreCancelled = true)
  public void damage(EntityDamageEvent e) {
    if (config.interruptOnDamage() && e.getEntity() instanceof Player p)
      cancelTravel(p.getUniqueId());
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    cancelTravel(e.getPlayer().getUniqueId());
    returnPoints.remove(e.getPlayer().getUniqueId());
    core.getIslandManager().rejectInvite(e.getPlayer().getUniqueId());
  }

  @EventHandler
  public void join(PlayerJoinEvent e) {
    if (!config.crossServer()) return;
    Player player = e.getPlayer();
    UUID id = player.getUniqueId();
    record Arrival(Island island, String warp) {}
    async(
        () ->
            pending
                .poll(id, config.serverName(), System.currentTimeMillis())
                .flatMap(
                    action ->
                        repository
                            .findById(action.island())
                            .map(i -> new Arrival(i, action.warp()))),
        arrival -> arrival.ifPresent(a -> go(player, a.island(), true, a.warp())),
        player);
  }

  @Override
  public void close() {
    if (closed) return;
    closing = true;
    for (UUID player : List.copyOf(travelling.keySet())) cancelTravel(player);
    returnPoints.clear();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (inFlight.get() > 0 && System.nanoTime() < deadline) {
      try {
        Runnable callback = completions.poll(100, TimeUnit.MILLISECONDS);
        if (callback != null) callback.run();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
    if (inFlight.get() != 0) throw new IllegalStateException("空岛操作尚未完成，拒绝关闭数据库连接池");
    closed = true;
    database.shutdown();
    try {
      if (!database.awaitTermination(30, TimeUnit.SECONDS))
        throw new IllegalStateException("空岛数据库任务尚未完成");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    pool.close();
  }
}
