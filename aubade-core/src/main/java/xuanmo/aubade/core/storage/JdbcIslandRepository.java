package xuanmo.aubade.core.storage;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.bukkit.Location;
import org.bukkit.World;
import xuanmo.arcartxsuite.api.aubade.island.*;
import xuanmo.arcartxsuite.api.aubade.storage.Repository;
import xuanmo.aubade.core.island.StoredIsland;

/** Portable SQL; an island and its access lists are committed together. */
public class JdbcIslandRepository implements Repository<Island> {
  private static final Gson JSON = new Gson();
  private final DataSource source;
  private final String prefix;

  public JdbcIslandRepository(DataSource source) {
    this(source, "aubade_");
  }

  public JdbcIslandRepository(DataSource source, String prefix) {
    this.source = source;
    this.prefix = StorageManager.validatePrefix(prefix);
  }

  @Override
  public void save(Island island) {
    String fields =
        "owner=?,name=?,description=?,world=?,center_x=?,center_y=?,center_z=?,"
            + "protection_range=?,`range`=?,game_mode=?,locked=?,purge_protected=?,flags=?,meta=?,"
            + "created_at=?,last_login=?,state=?,revision=?";
    try (Connection conn = source.getConnection()) {
      conn.setAutoCommit(false);
      try {
        int count;
        try (PreparedStatement ps =
            conn.prepareStatement(
                "UPDATE " + prefix + "islands SET " + fields + " WHERE id=? AND revision=?")) {
          bind(ps, island);
          ps.setLong(20, revision(island));
          count = ps.executeUpdate();
        }
        if (count == 0) {
          boolean exists;
          try (PreparedStatement ps =
              conn.prepareStatement("SELECT id FROM " + prefix + "islands WHERE id=?")) {
            ps.setString(1, island.getUniqueId().toString());
            try (ResultSet rs = ps.executeQuery()) {
              exists = rs.next();
            }
          }
          if (exists) throw new java.util.ConcurrentModificationException("岛屿数据已被其他操作更新，请重试");
          if (!exists
              && (revision(island) > 0
                  || Boolean.parseBoolean(
                      island.getMeta().getOrDefault("storage.persisted", "false"))))
            throw new java.util.ConcurrentModificationException("岛屿已被删除，不能重新插入旧快照");
          if (!exists)
            try (PreparedStatement ps =
                conn.prepareStatement(
                    "INSERT INTO "
                        + prefix
                        + "islands(owner,name,description,world,center_x,center_y,center_z,protection_range,`range`,game_mode,locked,purge_protected,flags,meta,created_at,last_login,state,revision,id)"
                        + " VALUES ("
                        + String.join(",", Collections.nCopies(19, "?"))
                        + ")")) {
              bind(ps, island);
              ps.executeUpdate();
            }
        }
        for (String table : List.of("members", "bans", "trusts")) {
          try (PreparedStatement ps =
              conn.prepareStatement("DELETE FROM " + prefix + table + " WHERE island_id=?")) {
            ps.setString(1, island.getUniqueId().toString());
            ps.executeUpdate();
          }
        }
        try (PreparedStatement ps =
            conn.prepareStatement(
                "INSERT INTO "
                    + prefix
                    + "members(island_id,player_uuid,role,trust_level,joined_at) VALUES"
                    + " (?,?,?,?,?)")) {
          for (var member : island.getMembers().values()) {
            ps.setString(1, island.getUniqueId().toString());
            ps.setString(2, member.getPlayerUUID().toString());
            ps.setString(3, member.getRole().name());
            ps.setInt(4, member.getTrustLevel());
            ps.setLong(5, member.getJoinedTime());
            ps.addBatch();
          }
          ps.executeBatch();
        }
        writeIds(conn, "bans", island.getUniqueId(), island.getBannedPlayers());
        writeIds(conn, "trusts", island.getUniqueId(), island.getTrustedPlayers());
        conn.commit();
        island.getMeta().put("storage.revision", Long.toString(revision(island) + 1));
        island.getMeta().put("storage.persisted", "true");
      } catch (Exception e) {
        conn.rollback();
        throw e;
      }
    } catch (Exception e) {
      throw new StorageException("保存岛屿失败: " + island.getUniqueId(), e);
    }
  }

  private void bind(PreparedStatement ps, Island island) throws SQLException {
    Location center = island.getCenter();
    ps.setString(1, island.getOwner().toString());
    ps.setString(2, island.getName());
    ps.setString(3, island.getDescription());
    ps.setString(4, StoredIsland.worldName(island));
    ps.setDouble(5, center != null ? center.getX() : 0);
    ps.setDouble(6, center != null ? center.getY() : 128);
    ps.setDouble(7, center != null ? center.getZ() : 0);
    ps.setInt(8, island.getProtectionRange());
    ps.setInt(9, island.getRange());
    ps.setString(10, StoredIsland.modeId(island));
    ps.setBoolean(11, island.isLocked());
    ps.setBoolean(12, island.isPurgeProtected());
    ps.setString(13, JSON.toJson(island.getFlags()));
    ps.setString(14, JSON.toJson(island.getMeta()));
    ps.setLong(15, island.getCreatedTime());
    ps.setLong(16, island.getLastLoginTime());
    ps.setString(
        17,
        JSON.toJson(
            new State(
                center != null ? center.getYaw() : 0, center != null ? center.getPitch() : 0)));
    ps.setLong(18, revision(island) + 1);
    ps.setString(19, island.getUniqueId().toString());
  }

  private void writeIds(Connection conn, String table, UUID id, Set<UUID> players)
      throws SQLException {
    try (PreparedStatement ps =
        conn.prepareStatement(
            "INSERT INTO " + prefix + table + "(island_id,player_uuid) VALUES (?,?)")) {
      for (UUID player : players) {
        ps.setString(1, id.toString());
        ps.setString(2, player.toString());
        ps.addBatch();
      }
      ps.executeBatch();
    }
  }

  @Override
  public void delete(Island island) {
    try (Connection conn = source.getConnection()) {
      conn.setAutoCommit(false);
      try {
        int deleted;
        try (PreparedStatement ps =
            conn.prepareStatement(
                "DELETE FROM " + prefix + "islands WHERE id=? AND owner=? AND revision=?")) {
          ps.setString(1, island.getUniqueId().toString());
          ps.setString(2, island.getOwner().toString());
          ps.setLong(3, revision(island));
          deleted = ps.executeUpdate();
        }
        if (deleted == 0)
          try (PreparedStatement ps =
              conn.prepareStatement("SELECT id FROM " + prefix + "islands WHERE id=?")) {
            ps.setString(1, island.getUniqueId().toString());
            try (ResultSet rs = ps.executeQuery()) {
              if (rs.next()) throw new SQLException("岛屿数据已更新，不能删除旧快照");
            }
          }
        for (String table : List.of("members", "bans", "trusts"))
          try (PreparedStatement ps =
              conn.prepareStatement("DELETE FROM " + prefix + table + " WHERE island_id=?")) {
            ps.setString(1, island.getUniqueId().toString());
            ps.executeUpdate();
          }
        conn.commit();
      } catch (SQLException e) {
        conn.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new StorageException("删除岛屿失败", e);
    }
  }

  public Optional<Island> findById(UUID id) {
    return find("id", id);
  }

  public Optional<Island> findByOwner(UUID owner) {
    return find("owner", owner);
  }

  private Optional<Island> find(String column, UUID value) {
    try (Connection conn = source.getConnection();
        PreparedStatement ps =
            conn.prepareStatement("SELECT * FROM " + prefix + "islands WHERE " + column + "=?")) {
      ps.setString(1, value.toString());
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? Optional.of(mapRow(conn, rs)) : Optional.empty();
      }
    } catch (SQLException | IllegalArgumentException e) {
      throw new StorageException("查询岛屿失败", e);
    }
  }

  public List<Island> findAll() {
    try (Connection conn = source.getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT * FROM " + prefix + "islands");
        ResultSet rs = ps.executeQuery()) {
      List<Island> islands = new ArrayList<>();
      while (rs.next()) islands.add(mapRow(conn, rs));
      return islands;
    } catch (SQLException | IllegalArgumentException e) {
      throw new StorageException("加载岛屿索引失败", e);
    }
  }

  public record PublicIsland(UUID id, UUID owner, String name, String mode, int radius) {}

  public record PublicPage(List<PublicIsland> rows, int page, int pages) {}

  public PublicPage publicPage(UUID viewer, int page, int size) {
    if (size < 1 || size > 100) throw new IllegalArgumentException("非法分页大小");
    String where =
        " FROM "
            + prefix
            + "islands i WHERE i.locked=FALSE AND NOT EXISTS(SELECT 1 FROM "
            + prefix
            + "bans b WHERE b.island_id=i.id AND b.player_uuid=?)";
    try (Connection conn = source.getConnection()) {
      long count;
      try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*)" + where)) {
        ps.setString(1, viewer.toString());
        try (ResultSet rs = ps.executeQuery()) {
          rs.next();
          count = rs.getLong(1);
        }
      }
      int pages = (int) Math.min(Integer.MAX_VALUE, Math.max(1, (count + size - 1) / size)),
          current = Math.max(0, Math.min(page, pages - 1));
      List<PublicIsland> rows = new ArrayList<>();
      try (PreparedStatement ps =
          conn.prepareStatement(
              "SELECT i.id,i.owner,i.name,i.game_mode,i.protection_range"
                  + where
                  + " ORDER BY i.created_at DESC,i.id LIMIT ? OFFSET ?")) {
        ps.setString(1, viewer.toString());
        ps.setInt(2, size);
        ps.setLong(3, (long) current * size);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next())
            rows.add(
                new PublicIsland(
                    UUID.fromString(rs.getString(1)),
                    UUID.fromString(rs.getString(2)),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getInt(5)));
        }
      }
      return new PublicPage(List.copyOf(rows), current, pages);
    } catch (SQLException e) {
      throw new StorageException("查询公开家园失败", e);
    }
  }

  private Island mapRow(Connection conn, ResultSet rs) throws SQLException {
    UUID id = UUID.fromString(rs.getString("id"));
    String worldName = rs.getString("world");
    World world =
        null; // Hydration may run on the database worker; Bukkit binding belongs to the manager.
    State state = JSON.fromJson(rs.getString("state"), State.class);
    if (state == null) state = new State(0, 0);
    Island island =
        new StoredIsland(
            id,
            UUID.fromString(rs.getString("owner")),
            new Location(
                world,
                rs.getDouble("center_x"),
                rs.getDouble("center_y"),
                rs.getDouble("center_z"),
                state.yaw,
                state.pitch),
            rs.getInt("protection_range"),
            rs.getInt("range"),
            world,
            null,
            rs.getString("game_mode"),
            worldName,
            rs.getLong("created_at"));
    island.setName(rs.getString("name"));
    island.setDescription(rs.getString("description"));
    island.setLocked(rs.getBoolean("locked"));
    island.setPurgeProtected(rs.getBoolean("purge_protected"));
    island.setLastLoginTime(rs.getLong("last_login"));
    Map<String, Boolean> flags =
        JSON.fromJson(rs.getString("flags"), new TypeToken<Map<String, Boolean>>() {}.getType());
    Map<String, String> meta =
        JSON.fromJson(rs.getString("meta"), new TypeToken<Map<String, String>>() {}.getType());
    if (flags != null) island.getFlags().putAll(flags);
    if (meta != null) island.getMeta().putAll(meta);
    island.getMeta().put("storage.revision", Long.toString(rs.getLong("revision")));
    island.getMeta().put("storage.persisted", "true");
    try (PreparedStatement ps =
        conn.prepareStatement(
            "SELECT player_uuid,role,trust_level,joined_at FROM "
                + prefix
                + "members WHERE island_id=?")) {
      ps.setString(1, id.toString());
      try (ResultSet members = ps.executeQuery()) {
        while (members.next()) {
          UUID player = UUID.fromString(members.getString(1));
          var member =
              new xuanmo.aubade.core.island.StoredIslandMember(
                  player, Role.valueOf(members.getString(2)), members.getLong(4));
          member.setTrustLevel(members.getInt(3));
          island.getMembers().put(player, member);
        }
      }
    }
    island
        .getMembers()
        .putIfAbsent(island.getOwner(), new IslandMember(island.getOwner(), Role.OWNER));
    readIds(conn, "bans", id, island.getBannedPlayers());
    readIds(conn, "trusts", id, island.getTrustedPlayers());
    return island;
  }

  private void readIds(Connection conn, String table, UUID id, Set<UUID> target)
      throws SQLException {
    try (PreparedStatement ps =
        conn.prepareStatement("SELECT player_uuid FROM " + prefix + table + " WHERE island_id=?")) {
      ps.setString(1, id.toString());
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) target.add(UUID.fromString(rs.getString(1)));
      }
    }
  }

  private record State(float yaw, float pitch) {}

  public static long revision(Island island) {
    return Long.parseLong(island.getMeta().getOrDefault("storage.revision", "0"));
  }

  public static Island snapshot(Island original) {
    Island copy =
        new StoredIsland(
            original.getUniqueId(),
            original.getOwner(),
            original.getCenter() != null ? original.getCenter().clone() : null,
            original.getProtectionRange(),
            original.getRange(),
            original.getWorld(),
            original.getGameMode(),
            StoredIsland.modeId(original),
            StoredIsland.worldName(original),
            original.getCreatedTime());
    copy.setName(original.getName());
    copy.setDescription(original.getDescription());
    copy.setLocked(original.isLocked());
    copy.setPurgeProtected(original.isPurgeProtected());
    copy.setLastLoginTime(original.getLastLoginTime());
    copy.getFlags().putAll(original.getFlags());
    copy.getMeta().putAll(original.getMeta());
    original
        .getMembers()
        .forEach(
            (id, member) -> {
              var entry =
                  new xuanmo.aubade.core.island.StoredIslandMember(
                      id, member.getRole(), member.getJoinedTime());
              entry.setTrustLevel(member.getTrustLevel());
              copy.getMembers().put(id, entry);
            });
    copy.getBannedPlayers().addAll(original.getBannedPlayers());
    copy.getTrustedPlayers().addAll(original.getTrustedPlayers());
    return copy;
  }
}
