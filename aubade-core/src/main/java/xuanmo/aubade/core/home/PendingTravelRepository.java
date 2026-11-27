package xuanmo.aubade.core.home;

import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import xuanmo.aubade.core.storage.*;

/** A destination node consumes a fresh pending action at most once. */
public final class PendingTravelRepository {
  private final DataSource source;
  private final String table;

  public record Travel(UUID island, String warp) {}

  public PendingTravelRepository(DataSource source, String prefix) {
    this.source = source;
    table = StorageManager.validatePrefix(prefix) + "pending";
  }

  public void put(UUID player, UUID island, String destination) {
    put(player, island, destination, "");
  }

  public void put(UUID player, UUID island, String destination, String warp) {
    try (Connection c = source.getConnection()) {
      c.setAutoCommit(false);
      try {
        try (PreparedStatement s =
            c.prepareStatement("DELETE FROM " + table + " WHERE player_uuid=?")) {
          s.setString(1, player.toString());
          s.executeUpdate();
        }
        try (PreparedStatement s =
            c.prepareStatement(
                "INSERT INTO "
                    + table
                    + "(player_uuid,island_id,target_node,nonce,created_at,warp_name)"
                    + " VALUES(?,?,?,?,?,?)")) {
          s.setString(1, player.toString());
          s.setString(2, island.toString());
          s.setString(3, destination);
          s.setString(4, UUID.randomUUID().toString());
          s.setLong(5, System.currentTimeMillis());
          s.setString(6, warp);
          s.executeUpdate();
        }
        c.commit();
      } catch (SQLException e) {
        c.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new StorageException("保存跨服待办失败", e);
    }
  }

  public Optional<Travel> poll(UUID player, String node, long now) {
    try (Connection c = source.getConnection()) {
      c.setAutoCommit(false);
      try {
        UUID island = null;
        String nonce = null;
        String warp = "";
        long created = 0;
        try (PreparedStatement s =
            c.prepareStatement(
                "SELECT island_id,nonce,created_at,warp_name FROM "
                    + table
                    + " WHERE player_uuid=? AND target_node=?")) {
          s.setString(1, player.toString());
          s.setString(2, node);
          try (ResultSet rs = s.executeQuery()) {
            if (rs.next()) {
              island = UUID.fromString(rs.getString(1));
              nonce = rs.getString(2);
              created = rs.getLong(3);
              warp = Objects.toString(rs.getString(4), "");
            }
          }
        }
        int deleted = 0;
        if (nonce != null)
          try (PreparedStatement s =
              c.prepareStatement("DELETE FROM " + table + " WHERE player_uuid=? AND nonce=?")) {
            s.setString(1, player.toString());
            s.setString(2, nonce);
            deleted = s.executeUpdate();
          }
        c.commit();
        return deleted == 1 && created <= now && now - created <= 120000
            ? Optional.of(new Travel(island, warp))
            : Optional.empty();
      } catch (SQLException e) {
        c.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new StorageException("读取跨服待办失败", e);
    }
  }
}
