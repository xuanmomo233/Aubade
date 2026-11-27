package xuanmo.aubade.core.world.pool;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.logging.Logger;

/** Immutable snapshots: a failed copy never replaces the last complete archive. */
public final class IslandArchive {
  private static final Gson JSON = new Gson();
  private static final List<String> TYPES = List.of("region", "entities", "poi");
  private final Path root;
  private final int slots, size;
  private final Logger logger;

  public record Entry(String path, String sha256) {}

  public record Manifest(int version, int slotSize, int baseX, int baseZ, List<Entry> files) {}

  public IslandArchive(Path root, int slots, int size, Logger logger) {
    this.root = root.toAbsolutePath().normalize();
    this.slots = slots;
    this.size = size;
    this.logger = logger;
  }

  public Path directory(UUID id) {
    return root.resolve(id.toString());
  }

  public boolean exists(UUID id) {
    return Files.isRegularFile(directory(id).resolve("current"));
  }

  public void archive(UUID id, Path world, int slot) throws IOException {
    int baseX = SlotAllocator.regionBaseX(slot, slots, size),
        baseZ = SlotAllocator.regionBaseZ(slot, slots, size);
    Path home = directory(id),
        snapshot = home.resolve("snapshots").resolve(UUID.randomUUID().toString());
    Files.createDirectories(snapshot);
    List<Entry> entries = new ArrayList<>();
    for (String type : TYPES)
      for (int x = 0; x < size / 512; x++)
        for (int z = 0; z < size / 512; z++) {
          Path source =
              world.resolve(type).resolve("r." + (baseX + x) + "." + (baseZ + z) + ".mca");
          if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) continue;
          if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("槽位包含非法区块文件: " + source);
          validateMca(source);
          String name = type + "/r." + x + "." + z + ".mca";
          Path target = snapshot.resolve(name);
          Files.createDirectories(target.getParent());
          Files.copy(source, target);
          entries.add(new Entry(name, hash(target)));
        }
    publish(home, snapshot, new Manifest(1, size, baseX, baseZ, List.copyOf(entries)));
  }

  private void publish(Path home, Path snapshot, Manifest manifest) throws IOException {
    String previous =
        Files.isRegularFile(home.resolve("current"))
            ? Files.readString(home.resolve("current"), StandardCharsets.UTF_8).trim()
            : "";
    Files.writeString(
        snapshot.resolve("manifest.json"), JSON.toJson(manifest), StandardCharsets.UTF_8);
    Path temp = home.resolve("current.tmp");
    Files.writeString(temp, snapshot.getFileName().toString(), StandardCharsets.UTF_8);
    atomicReplace(temp, home.resolve("current"));
    // Keep the current and previous complete snapshot, rather than growing without bound.
    try (var directories = Files.list(home.resolve("snapshots"))) {
      for (Path candidate : directories.toList()) {
        String name = candidate.getFileName().toString();
        if (name.equals(snapshot.getFileName().toString())
            || name.equals(previous)
            || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) continue;
        try {
          UUID.fromString(name);
        } catch (IllegalArgumentException ignored) {
          continue;
        }
        deleteTree(candidate);
      }
    } catch (IOException e) {
      logger.warning("旧家园快照清理失败，已保留当前快照: " + e.getMessage());
    }
  }

  public void restore(UUID id, Path world, int slot) throws IOException {
    Path snapshot = current(id);
    Manifest meta = readManifest(snapshot);
    if (meta.slotSize != size) throw new IOException("家园存档槽位尺寸不匹配: " + id);
    for (Entry entry : meta.files) {
      Path source = checkedFile(snapshot, entry.path);
      if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
          || !hash(source).equals(entry.sha256))
        throw new IOException("家园存档缺失或校验失败: " + entry.path);
      validateMca(source);
      Path target = destination(world, entry.path, slot);
      if (Files.exists(target)) throw new IOException("目标槽位已有文件，拒绝覆盖: " + target);
    }
    // Stage all transforms away from the world. Publish only after all files passed.
    Path stage = directory(id).resolve("restore-" + UUID.randomUUID());
    Files.createDirectories(stage);
    try {
      int dx = SlotAllocator.regionBaseX(slot, slots, size) - meta.baseX,
          dz = SlotAllocator.regionBaseZ(slot, slots, size) - meta.baseZ;
      for (Entry entry : meta.files) {
        Path temp = stage.resolve(entry.path);
        Files.createDirectories(temp.getParent());
        Files.copy(checkedFile(snapshot, entry.path), temp);
        if (dx != 0 || dz != 0)
          RegionRelocator.relocateFile(temp.toFile(), entry.path.split("/")[0], dx, dz, logger);
      }
      for (Entry entry : meta.files) {
        Path target = destination(world, entry.path, slot);
        Files.createDirectories(target.getParent());
        Files.move(stage.resolve(entry.path), target);
      }
    } finally {
      deleteTree(stage);
    }
  }

  public Manifest manifest(UUID id) throws IOException {
    return readManifest(current(id));
  }

  private Path current(UUID id) throws IOException {
    String name = Files.readString(directory(id).resolve("current"), StandardCharsets.UTF_8).trim();
    try {
      UUID.fromString(name);
    } catch (IllegalArgumentException e) {
      throw new IOException("无效家园快照指针", e);
    }
    return directory(id).resolve("snapshots").resolve(name);
  }

  private static Manifest readManifest(Path path) throws IOException {
    try {
      Manifest meta =
          JSON.fromJson(
              Files.readString(path.resolve("manifest.json"), StandardCharsets.UTF_8),
              Manifest.class);
      if (meta == null || meta.version != 1 || meta.files == null)
        throw new IOException("无效家园快照清单");
      Set<String> names = new HashSet<>();
      for (Entry entry : meta.files)
        if (entry == null || entry.sha256 == null || !names.add(entry.path))
          throw new IOException("重复或损坏的快照条目");
      return meta;
    } catch (RuntimeException e) {
      throw new IOException("无法读取家园快照", e);
    }
  }

  private Path destination(Path world, String name, int slot) throws IOException {
    checkedFile(world, name);
    String[] parts = name.split("/");
    String[] coordinate = parts[1].split("\\.");
    int x = Integer.parseInt(coordinate[1]), z = Integer.parseInt(coordinate[2]);
    if (x < 0 || z < 0 || x >= size / 512 || z >= size / 512)
      throw new IOException("快照条目超出槽位: " + name);
    return world
        .resolve(parts[0])
        .resolve(
            "r."
                + (SlotAllocator.regionBaseX(slot, slots, size) + x)
                + "."
                + (SlotAllocator.regionBaseZ(slot, slots, size) + z)
                + ".mca");
  }

  private static Path checkedFile(Path root, String name) throws IOException {
    if (name == null || !name.matches("(region|entities|poi)/r\\.[0-9]+\\.[0-9]+\\.mca"))
      throw new IOException("非法快照条目: " + name);
    Path path = root.resolve(name).normalize();
    if (!path.startsWith(root.normalize())) throw new IOException("快照路径越界");
    return path;
  }

  private static String hash(Path path) throws IOException {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (var input = Files.newInputStream(path)) {
        byte[] buffer = new byte[65536];
        int n;
        while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void validateMca(Path path) throws IOException {
    try (var file = new java.io.RandomAccessFile(path.toFile(), "r")) {
      if (file.length() < 8192) throw new IOException("MCA 文件头损坏: " + path);
      int[] locations = new int[1024];
      for (int i = 0; i < locations.length; i++) locations[i] = file.readInt();
      for (int location : locations) {
        if (location == 0) continue;
        int offset = location >>> 8, sectors = location & 255;
        if (offset < 2 || sectors == 0 || (long) offset * 4096 + 5 > file.length())
          throw new IOException("MCA 区块索引损坏: " + path);
        file.seek((long) offset * 4096);
        int length = file.readInt();
        int compression = file.readUnsignedByte();
        if ((compression & 128) != 0) throw new IOException("发现外置 MCC 区块，已保留原世界并停止归档: " + path);
        if (compression < 1 || compression > 3)
          throw new IOException("MCA 压缩格式暂不支持，已保留原世界: " + compression);
        if (length <= 1
            || length > sectors * 4096 - 4
            || (long) offset * 4096 + 4 + length > file.length())
          throw new IOException("MCA 区块长度损坏: " + path);
      }
    }
  }

  public static void atomicReplace(Path source, Path target) throws IOException {
    try {
      Files.move(
          source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  public static void deleteTree(Path path) throws IOException {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
    try (var files = Files.walk(path)) {
      for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
  }
}
