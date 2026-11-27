package xuanmo.aubade.core.world.pool;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IslandArchiveTest {
  @TempDir Path root;

  private IslandArchive archive() {
    return new IslandArchive(root.resolve("homes"), 16, 1024, Logger.getAnonymousLogger());
  }

  private void mca(Path world, String type, int x, int z) throws Exception {
    Path file = world.resolve(type).resolve("r." + x + "." + z + ".mca");
    Files.createDirectories(file.getParent());
    Files.write(file, new byte[8192]);
  }

  @Test
  void externalChunkReferenceKeepsOriginalWorldAndPreviousSnapshot() throws Exception {
    var archive = archive();
    UUID id = UUID.randomUUID();
    Path world = root.resolve("world");
    mca(world, "region", 2, 2);
    archive.archive(id, world, 0);
    String previous = Files.readString(archive.directory(id).resolve("current"));
    try (var file =
        new java.io.RandomAccessFile(world.resolve("region/r.2.2.mca").toFile(), "rw")) {
      file.setLength(12288);
      file.seek(0);
      file.writeInt((2 << 8) | 1);
      file.seek(8192);
      file.writeInt(2);
      file.writeByte(130);
      file.writeByte(0);
    }
    assertThrows(java.io.IOException.class, () -> archive.archive(id, world, 0));
    assertEquals(previous, Files.readString(archive.directory(id).resolve("current")));
    assertTrue(Files.exists(world.resolve("region/r.2.2.mca")));
  }

  @Test
  void restoresThreeKindsIntoAnotherSlotWithoutChangingSnapshot() throws Exception {
    var archive = archive();
    UUID id = UUID.randomUUID();
    Path source = root.resolve("world");
    for (String type : new String[] {"region", "entities", "poi"}) mca(source, type, 2, 2);
    archive.archive(id, source, 0);
    String pointer = Files.readString(archive.directory(id).resolve("current"));
    Path target = root.resolve("new-world");
    archive.restore(id, target, 1);
    for (String type : new String[] {"region", "entities", "poi"})
      assertTrue(Files.isRegularFile(target.resolve(type).resolve("r.4.2.mca")));
    assertEquals(pointer, Files.readString(archive.directory(id).resolve("current")));
    assertEquals(3, archive.manifest(id).files().size());
  }

  @Test
  void neverOverwritesAnOccupiedDestination() throws Exception {
    var archive = archive();
    UUID id = UUID.randomUUID();
    Path source = root.resolve("world");
    mca(source, "region", 2, 2);
    archive.archive(id, source, 0);
    Path target = root.resolve("new-world");
    mca(target, "region", 4, 2);
    byte[] original = Files.readAllBytes(target.resolve("region/r.4.2.mca"));
    assertThrows(java.io.IOException.class, () -> archive.restore(id, target, 1));
    assertArrayEquals(original, Files.readAllBytes(target.resolve("region/r.4.2.mca")));
  }

  @Test
  void failedNewSnapshotLeavesPreviousGenerationUsable() throws Exception {
    var archive = archive();
    UUID id = UUID.randomUUID();
    Path world = root.resolve("world");
    mca(world, "region", 2, 2);
    archive.archive(id, world, 0);
    String previous = Files.readString(archive.directory(id).resolve("current"));
    Files.createDirectories(world.resolve("region/r.3.2.mca"));
    assertThrows(java.io.IOException.class, () -> archive.archive(id, world, 0));
    assertEquals(previous, Files.readString(archive.directory(id).resolve("current")));
    archive.restore(id, root.resolve("restore"), 0);
    assertTrue(Files.exists(root.resolve("restore/region/r.2.2.mca")));
  }

  @Test
  void checksumFailurePublishesNoPartialWorldFiles() throws Exception {
    var archive = archive();
    UUID id = UUID.randomUUID();
    Path world = root.resolve("world");
    mca(world, "region", 2, 2);
    mca(world, "entities", 2, 2);
    archive.archive(id, world, 0);
    String current = Files.readString(archive.directory(id).resolve("current"));
    Path snapshot = archive.directory(id).resolve("snapshots").resolve(current);
    Files.write(snapshot.resolve("entities/r.0.0.mca"), new byte[] {1, 2, 3});
    Path target = root.resolve("target");
    assertThrows(java.io.IOException.class, () -> archive.restore(id, target, 1));
    assertFalse(Files.exists(target));
  }

  @Test
  void missingArchiveNeverCreatesAnEmptyWorld() throws Exception {
    Path target = root.resolve("target");
    assertThrows(java.io.IOException.class, () -> archive().restore(UUID.randomUUID(), target, 0));
    assertFalse(Files.exists(target));
  }
}
