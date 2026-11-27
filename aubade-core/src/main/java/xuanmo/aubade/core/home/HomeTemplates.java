package xuanmo.aubade.core.home;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.bukkit.*;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.world.pool.HomeRegion;

/** WorldEdit types stay isolated so it remains a true optional dependency. */
public final class HomeTemplates {
  private final AubadeCore core;
  private final Path directory;

  public HomeTemplates(AubadeCore core) {
    this.core = core;
    directory = core.getDataFolder().toPath().resolve("templates");
  }

  public List<String> list() {
    List<String> result = new ArrayList<>();
    if (Files.isDirectory(directory))
      try (var files = Files.list(directory)) {
        files
            .filter(Files::isRegularFile)
            .filter(p -> p.getFileName().toString().endsWith(".schem"))
            .map(p -> p.getFileName().toString().replaceFirst("\\.schem$", ""))
            .sorted()
            .forEach(result::add);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    return result;
  }

  public boolean available(String template) {
    var plugin = core.getServer().getPluginManager().getPlugin("WorldEdit");
    return plugin != null && plugin.isEnabled();
  }

  public void paste(String template, World world, HomeRegion region) throws Exception {
    if (!list().contains(template)) throw new IllegalArgumentException("未知家园模板: " + template);
    if (!available(template)) throw new IllegalStateException("此模板需要 WorldEdit");
    WorldEditSupport.paste(directory.resolve(template + ".schem").toFile(), world, region);
  }

  private static final class WorldEditSupport {
    static void paste(File file, World world, HomeRegion region) throws Exception {
      var format = com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats.findByFile(file);
      if (format == null) throw new IOException("无法识别模板格式");
      try (var reader = format.getReader(new FileInputStream(file));
          var session =
              com.sk89q.worldedit.WorldEdit.getInstance()
                  .newEditSession(com.sk89q.worldedit.bukkit.BukkitAdapter.adapt(world))) {
        var clipboard = reader.read();
        var min = clipboard.getRegion().getMinimumPoint();
        var dimensions = clipboard.getDimensions();
        var origin = clipboard.getOrigin();
        if (dimensions.getX() > region.usableRadius() * 2
            || dimensions.getZ() > region.usableRadius() * 2
            || 64 + dimensions.getY() > world.getMaxHeight())
          throw new IllegalArgumentException("模板超出家园初始可用范围");
        var position =
            com.sk89q.worldedit.math.BlockVector3.at(
                region.centerX() - dimensions.getX() / 2 - min.getX() + origin.getX(),
                64 - min.getY() + origin.getY(),
                region.centerZ() - dimensions.getZ() / 2 - min.getZ() + origin.getZ());
        com.sk89q.worldedit.function.operation.Operations.complete(
            new com.sk89q.worldedit.session.ClipboardHolder(clipboard)
                .createPaste(session)
                .to(position)
                .ignoreAirBlocks(true)
                .build());
      }
    }
  }
}
