package xuanmo.aubade.core.world.pool;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.home.HomeConfiguration;
import xuanmo.aubade.core.world.SkyBlockChunkGenerator;

/** One-use, region-aligned slots. Only a successfully unloaded world can be archived. */
public final class IslandPool implements AutoCloseable {
  public record Placement(UUID island, int world, int slot, boolean ready) {}

  private static final Gson JSON = new Gson();
  private final AubadeCore core;
  private final HomeConfiguration config;
  private final Path stateFile, worldsRoot;
  private final IslandArchive archives;
  private final Map<UUID, Placement> placements = new ConcurrentHashMap<>();
  private final Map<Integer, World> loaded = new HashMap<>();
  private final Map<Integer, Set<Integer>> used = new HashMap<>();
  private final Map<Integer, Long> emptySince = new HashMap<>();
  private final Set<Integer> retiring = ConcurrentHashMap.newKeySet();
  private final Set<Integer> knownWorlds = ConcurrentHashMap.newKeySet();
  private final ExecutorService io =
      Executors.newSingleThreadExecutor(
          r -> {
            var t = new Thread(r, "Aubade-archive");
            t.setDaemon(true);
            return t;
          });
  private String poolId = UUID.randomUUID().toString();
  private volatile boolean closed;
  private java.nio.channels.FileChannel lockChannel;
  private java.nio.channels.FileLock ownershipLock;

  private record Journal(
      int version,
      String poolId,
      String prefix,
      int slots,
      int size,
      Set<Integer> worlds,
      List<Placement> placements) {}

  public IslandPool(AubadeCore core, HomeConfiguration config) {
    this(core, config, core.getServer().getWorldContainer().toPath());
  }

  public IslandPool(AubadeCore core, HomeConfiguration config, Path worldRoot) {
    this.core = core;
    this.config = config;
    stateFile = core.getDataFolder().toPath().resolve("pool-state.json");
    worldsRoot = worldRoot.toAbsolutePath().normalize();
    archives =
        new IslandArchive(
            core.getDataFolder().toPath().resolve("homes"),
            config.slotsPerWorld(),
            config.slotSize(),
            core.getLogger());
  }

  public IslandArchive archives() {
    return archives;
  }

  public String worldName(int index) {
    return config.worldPrefix() + index;
  }

  private Path worldDirectory(int index) {
    if (index < 0 || index >= 1024) throw new IllegalArgumentException("世界池索引越界");
    return worldsRoot.resolve(worldName(index));
  }

  public void start() throws IOException {
    Files.createDirectories(stateFile.getParent());
    lockChannel =
        java.nio.channels.FileChannel.open(
            stateFile.resolveSibling("pool.lock"),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE);
    try {
      ownershipLock = lockChannel.tryLock();
      if (ownershipLock == null) {
        lockChannel.close();
        lockChannel = null;
        throw new IOException("另一世界池仍在处理归档，请稍后重载");
      }
    } catch (java.nio.channels.OverlappingFileLockException e) {
      lockChannel.close();
      lockChannel = null;
      throw new IOException("另一世界池仍在处理归档，请稍后重载", e);
    }
    if (Files.exists(stateFile)) {
      Journal journal;
      try {
        journal = JSON.fromJson(Files.readString(stateFile, StandardCharsets.UTF_8), Journal.class);
      } catch (RuntimeException e) {
        throw new IOException("世界池台账损坏，已停止启动以保护存档", e);
      }
      if (journal == null
          || journal.version != 1
          || journal.worlds == null
          || journal.placements == null) throw new IOException("世界池台账格式损坏");
      boolean changed =
          !config.worldPrefix().equals(journal.prefix)
              || journal.slots != config.slotsPerWorld()
              || journal.size != config.slotSize();
      if (changed
          && (!journal.worlds.isEmpty() || !journal.placements.isEmpty() || hasArchiveData()))
        throw new IOException("槽位几何不匹配，不能直接修改已有空岛的世界池尺寸");
      poolId = journal.poolId;
      UUID.fromString(poolId);
      knownWorlds.addAll(journal.worlds);
      Set<String> occupied = new HashSet<>();
      for (Placement p : journal.placements) {
        if (p.slot < 0
            || p.slot >= config.slotsPerWorld()
            || placements.putIfAbsent(p.island, p) != null)
          throw new IOException("世界池台账存在重复或无效停放记录");
        if (!knownWorlds.contains(p.world) || !occupied.add(p.world + ":" + p.slot))
          throw new IOException("世界池存在重复槽位");
      }
      for (int index : knownWorlds) recover(index);
    }
    saveJournal();
    core.repeat(this::sweep, config.sweepSeconds() * 20, config.sweepSeconds() * 20);
  }

  private boolean hasArchiveData() throws IOException {
    Path directory = core.getDataFolder().toPath().resolve("homes");
    if (!Files.isDirectory(directory)) return false;
    try (var entries = Files.list(directory)) {
      return entries.anyMatch(path -> Files.isRegularFile(path.resolve("current")));
    }
  }

  private void recover(int index) throws IOException {
    Path dir = worldDirectory(index);
    if (core.getServer().getWorld(worldName(index)) != null)
      throw new IOException("池世界仍在运行，拒绝归档或覆写: " + worldName(index));
    List<Placement> entries = placements.values().stream().filter(p -> p.world == index).toList();
    boolean exists = Files.isDirectory(dir);
    if (exists) {
      verifyOwned(dir);
      for (Placement placement : entries) {
        if (placement.ready) archives.archive(placement.island, dir, placement.slot);
      }
    } else if (entries.stream().anyMatch(Placement::ready)) {
      throw new IOException("运行世界目录缺失，无法恢复空岛: " + worldName(index));
    }

    entries.forEach(placement -> placements.remove(placement.island));
    try {
      saveJournal();
    } catch (IOException error) {
      entries.forEach(placement -> placements.put(placement.island, placement));
      throw error;
    }

    if (!exists) return;
    if (entries.stream().anyMatch(placement -> !placement.ready)) {
      Path recovery =
          core.getDataFolder()
              .toPath()
              .resolve("recovery")
              .resolve(worldName(index) + "-" + UUID.randomUUID());
      Files.createDirectories(recovery.getParent());
      Files.move(dir, recovery);
    } else {
      IslandArchive.deleteTree(dir);
    }
  }

  @FunctionalInterface
  public interface Initializer {
    void build(Placement placement) throws Exception;
  }

  public Placement create(Island island, Initializer initializer) throws IOException {
    if (placements.containsKey(island.getUniqueId()) || archives.exists(island.getUniqueId())) {
      throw new IOException("空岛已经存在");
    }
    return place(island, Objects.requireNonNull(initializer));
  }

  public Placement ensureParked(Island island) throws IOException {
    return place(island, null);
  }

  private Placement place(Island island, Initializer initializer) throws IOException {
    boolean fresh = initializer != null;
    requireMain();
    if (closed) throw new IOException("空岛世界池正在关闭");
    Placement existing = placements.get(island.getUniqueId());
    if (existing != null) {
      if (!existing.ready || retiring.contains(existing.world))
        throw new IOException("空岛正在恢复或归档，请稍后再试");
      if (!loaded.containsKey(existing.world)) {
        Path dir = worldDirectory(existing.world);
        verifyOwned(dir);
        World world =
            new WorldCreator(worldName(existing.world))
                .generator(new SkyBlockChunkGenerator())
                .generateStructures(false)
                .keepSpawnLoaded(net.kyori.adventure.util.TriState.FALSE)
                .createWorld();
        if (world == null) throw new IOException("无法重新加载保留的空岛世界");
        applyWorldSettings(world);
        loaded.put(existing.world, world);
      }
      bind(island, existing);
      emptySince.remove(existing.world);
      return existing;
    }
    if (!fresh && !archives.exists(island.getUniqueId()))
      throw new IOException("空岛存档缺失，已拒绝生成空地覆盖数据");
    int chosen = -1, slot = -1;
    for (int pass = 0; pass < 2 && chosen < 0; pass++)
      for (int index = 0; index < config.maxWorlds(); index++) {
        if (retiring.contains(index) || (loaded.containsKey(index) != (pass == 0))) continue;
        Path dir = worldDirectory(index);
        if (!loaded.containsKey(index) && Files.exists(dir)) continue;
        if (!loaded.containsKey(index) && !Files.exists(dir)) used.remove(index);
        int free = freeSlot(index);
        if (free >= 0) {
          chosen = index;
          slot = free;
          break;
        }
      }
    if (chosen < 0) throw new IOException("空岛世界池已满");
    Placement preparing = new Placement(island.getUniqueId(), chosen, slot, false);
    placements.put(preparing.island, preparing);
    used.computeIfAbsent(chosen, k -> new HashSet<>()).add(slot);
    knownWorlds.add(chosen);
    saveJournal();
    Path dir = worldDirectory(chosen);
    try {
      if (!Files.exists(dir)) {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(".aubade-pool"), poolId, StandardCharsets.UTF_8);
      }
      verifyOwned(dir);
      if (!fresh) archives.restore(preparing.island, dir, slot);
      World world = loaded.get(chosen);
      if (world == null) {
        world =
            new WorldCreator(worldName(chosen))
                .generator(new SkyBlockChunkGenerator())
                .generateStructures(false)
                .keepSpawnLoaded(net.kyori.adventure.util.TriState.FALSE)
                .createWorld();
        if (world == null) throw new IOException("无法加载空岛世界");
        applyWorldSettings(world);
        loaded.put(chosen, world);
      }
      if (fresh) {
        attachLocation(island, preparing, world);
        initializer.build(preparing);
      }
      Placement ready = new Placement(preparing.island, chosen, slot, true);
      placements.put(ready.island, ready);
      saveJournal();
      bind(island, ready);
      emptySince.remove(ready.world);
      return ready;
    } catch (Exception e) {
      // Leave PREPARING in the journal for conservative restart recovery.
      throw new IOException("空岛停放失败，已保留台账和源快照", e);
    }
  }

  private void applyWorldSettings(World world) {
    world.setKeepSpawnInMemory(false);
    world.setSimulationDistance(config.simulationDistance());
    world.setViewDistance(config.simulationDistance());
    world.setAutoSave(true);
    world.setGameRule(GameRule.DO_FIRE_TICK, false);
    world.setGameRule(GameRule.MOB_GRIEFING, false);
  }

  private int freeSlot(int index) {
    Set<Integer> burned = used.computeIfAbsent(index, k -> new HashSet<>());
    World world = loaded.get(index);
    if (world != null) {
      for (Chunk chunk : world.getLoadedChunks())
        SlotAllocator.slotIndexAt(
                0, config.slotsPerWorld(), config.slotSize(), chunk.getX() * 16, chunk.getZ() * 16)
            .ifPresent(burned::add);
      for (Player player : world.getPlayers()) {
        int distance = Math.max(config.simulationDistance(), world.getViewDistance()) * 16;
        for (int i = 0; i < config.slotsPerWorld(); i++) {
          HomeRegion r = SlotAllocator.regionOf(i, config.slotsPerWorld(), config.slotSize(), 0);
          Location at = player.getLocation();
          if (Math.abs(at.getX() - r.centerX()) <= config.slotSize() / 2 + distance
              && Math.abs(at.getZ() - r.centerZ()) <= config.slotSize() / 2 + distance)
            burned.add(i);
        }
      }
    }
    for (int slot = 0; slot < config.slotsPerWorld(); slot++) {
      final int candidate = slot;
      if (burned.contains(slot)
          || placements.values().stream().anyMatch(p -> p.world == index && p.slot == candidate))
        continue;
      if (hasFiles(worldDirectory(index), slot)) {
        burned.add(slot);
        continue;
      }
      return slot;
    }
    return -1;
  }

  private boolean hasFiles(Path dir, int slot) {
    int bx = SlotAllocator.regionBaseX(slot, config.slotsPerWorld(), config.slotSize()),
        bz = SlotAllocator.regionBaseZ(slot, config.slotsPerWorld(), config.slotSize());
    for (String type : List.of("region", "entities", "poi"))
      for (int x = 0; x < config.slotSize() / 512; x++)
        for (int z = 0; z < config.slotSize() / 512; z++)
          if (Files.exists(dir.resolve(type).resolve("r." + (bx + x) + "." + (bz + z) + ".mca")))
            return true;
    return false;
  }

  private void bind(Island island, Placement p) throws IOException {
    World world = loaded.get(p.world);
    if (world == null) throw new IOException("空岛世界未就绪");
    core.getIslandManager().getGrid().unregisterIsland(island);
    attachLocation(island, p, world);
    core.getIslandManager().getGrid().registerIsland(island);
  }

  public HomeRegion region(Placement p, int radius) {
    return SlotAllocator.regionOf(p.slot, config.slotsPerWorld(), config.slotSize(), radius);
  }

  public Optional<Placement> placement(UUID id) {
    return Optional.ofNullable(placements.get(id));
  }

  public Optional<Location> mountedOrigin(UUID id, int radius) {
    requireMain();
    Placement placement = placements.get(id);
    if (placement == null || !placement.ready || retiring.contains(placement.world)) return Optional.empty();
    World world = loaded.get(placement.world);
    if (world == null) return Optional.empty();
    HomeRegion region = region(placement, radius);
    return Optional.of(new Location(world, region.centerX(), 64, region.centerZ()));
  }

  public void attachView(Island island) {
    Placement p = placements.get(island.getUniqueId());
    if (p == null || !p.ready || !loaded.containsKey(p.world) || retiring.contains(p.world)) return;
    attachLocation(island, p, loaded.get(p.world));
  }

  private void attachLocation(Island island, Placement p, World world) {
    HomeRegion region = region(p, island.getProtectionRange());
    island.setWorld(world);
    island.setCenter(new Location(world, region.centerX(), 64, region.centerZ()));
  }

  public Optional<UUID> islandAt(Location loc) {
    if (loc == null || loc.getWorld() == null) return Optional.empty();
    int index = indexOf(loc.getWorld().getName());
    if (index < 0) return Optional.empty();
    var slot =
        SlotAllocator.slotIndexAt(
            0, config.slotsPerWorld(), config.slotSize(), loc.getX(), loc.getZ());
    return slot.isEmpty()
        ? Optional.empty()
        : placements.values().stream()
            .filter(p -> p.world == index && p.slot == slot.getAsInt() && p.ready)
            .map(Placement::island)
            .findFirst();
  }

  public boolean isPoolWorld(World world) {
    return world != null && indexOf(world.getName()) >= 0;
  }

  private int indexOf(String name) {
    if (!name.startsWith(config.worldPrefix())) return -1;
    try {
      int index = Integer.parseInt(name.substring(config.worldPrefix().length()));
      return knownWorlds.contains(index) ? index : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private void sweep() {
    long now = System.currentTimeMillis();
    for (var entry : List.copyOf(loaded.entrySet())) {
      if (!entry.getValue().getPlayers().isEmpty()) {
        emptySince.remove(entry.getKey());
        continue;
      }
      long since = emptySince.computeIfAbsent(entry.getKey(), k -> now);
      if (now - since >= config.unloadSeconds() * 1000) unload(entry.getKey(), false);
    }
  }

  public boolean unload(int index, boolean synchronous) {
    requireMain();
    World world = loaded.get(index);
    if (world == null || !world.getPlayers().isEmpty()) return false;
    world.save();
    if (!Bukkit.unloadWorld(world, true)) {
      core.getLogger().warning("空岛世界卸载被阻止，保留运行数据: " + worldName(index));
      return false;
    }
    loaded.remove(index);
    emptySince.remove(index);
    retiring.add(index);
    List<Placement> entries = placements.values().stream().filter(p -> p.world == index).toList();
    for (Placement p : entries)
      core.getIslandManager()
          .getIslandById(p.island)
          .ifPresent(
              island -> {
                core.getIslandManager().getGrid().unregisterIsland(island);
                island.setWorld(null);
                if (island.getCenter() != null) island.getCenter().setWorld(null);
              });
    Runnable retire =
        () -> {
          try {
            Path dir = worldDirectory(index);
            verifyOwned(dir);
            for (Placement p : entries) if (p.ready) archives.archive(p.island, dir, p.slot);
            for (Placement p : entries) placements.remove(p.island, p);
            try {
              saveJournal();
            } catch (IOException e) {
              entries.forEach(p -> placements.put(p.island, p));
              throw e;
            }
            IslandArchive.deleteTree(dir);
          } catch (Exception e) {
            core.getLogger().severe("空岛归档失败，保留世界目录及停放台账: " + e.getMessage());
          } finally {
            retiring.remove(index);
          }
        };
    if (synchronous) retire.run();
    else io.execute(retire);
    return true;
  }

  private synchronized void saveJournal() throws IOException {
    Files.createDirectories(stateFile.getParent());
    Path temp = stateFile.resolveSibling("pool-state.json.tmp");
    Files.writeString(
        temp,
        JSON.toJson(
            new Journal(
                1,
                poolId,
                config.worldPrefix(),
                config.slotsPerWorld(),
                config.slotSize(),
                Set.copyOf(knownWorlds),
                List.copyOf(placements.values()))),
        StandardCharsets.UTF_8);
    IslandArchive.atomicReplace(temp, stateFile);
  }

  private void verifyOwned(Path dir) throws IOException {
    if (Files.isSymbolicLink(dir)
        || !dir.normalize().startsWith(worldsRoot)
        || !poolId.equals(
            Files.readString(dir.resolve(".aubade-pool"), StandardCharsets.UTF_8).trim()))
      throw new IOException("世界目录不属于当前空岛池，拒绝处理: " + dir);
  }

  private void requireMain() {
    if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("世界池操作必须在主线程执行");
  }

  public int loadedCount() {
    return loaded.size();
  }

  public Set<UUID> activeIslands() {
    Set<UUID> ids = new HashSet<>();
    for (Placement p : placements.values())
      if (p.ready && loaded.containsKey(p.world) && !retiring.contains(p.world)) ids.add(p.island);
    return Set.copyOf(ids);
  }

  public void discard(Island island) {
    requireMain();
    World fallback =
        core.getServer().getWorlds().stream().filter(w -> !isPoolWorld(w)).findFirst().orElse(null);
    if (fallback != null && island.getWorld() != null)
      for (Player player : List.copyOf(island.getWorld().getPlayers()))
        if (islandAt(player.getLocation()).filter(island.getUniqueId()::equals).isPresent())
          player.teleport(fallback.getSpawnLocation());
    placements.remove(island.getUniqueId());
    try {
      saveJournal();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @Override
  public void close() {
    requireMain();
    closed = true;
    World fallback =
        core.getServer().getWorlds().stream().filter(w -> !isPoolWorld(w)).findFirst().orElse(null);
    for (World world : List.copyOf(loaded.values()))
      for (Player player : List.copyOf(world.getPlayers()))
        if (fallback != null) player.teleport(fallback.getSpawnLocation());
    io.shutdown();
    try {
      if (!io.awaitTermination(30, TimeUnit.SECONDS)) {
        Thread waiter =
            new Thread(
                () -> {
                  try {
                    while (!io.awaitTermination(30, TimeUnit.SECONDS)) {}
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  } finally {
                    releaseLock();
                  }
                },
                "Aubade-pool-close");
        waiter.setDaemon(true);
        waiter.start();
        throw new IllegalStateException("归档任务仍在运行，已保留世界目录并锁定后续加载");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    for (int index : List.copyOf(loaded.keySet()))
      if (!unload(index, true)) core.getLogger().severe("空岛世界无法卸载，已保留原世界与台账: " + worldName(index));
    releaseLock();
  }

  private synchronized void releaseLock() {
    try {
      if (ownershipLock != null && ownershipLock.isValid()) ownershipLock.release();
      if (lockChannel != null) lockChannel.close();
    } catch (IOException e) {
      core.getLogger().warning("世界池锁释放失败: " + e.getMessage());
    }
    ownershipLock = null;
    lockChannel = null;
  }
}
