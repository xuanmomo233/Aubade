package xuanmo.aubade.core.storage;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import xuanmo.arcartxsuite.api.aubade.player.SkyPlayer;
import xuanmo.arcartxsuite.api.aubade.storage.Repository;

public class JdbcPlayerRepository implements Repository<SkyPlayer> {
  private static final Gson JSON = new Gson();
  private final DataSource source;
  private final String table;

  public JdbcPlayerRepository(DataSource source) {
    this(source, "aubade_");
  }

  public JdbcPlayerRepository(DataSource source, String prefix) {
    this.source = source;
    table = StorageManager.validatePrefix(prefix) + "players";
  }

  @Override
  public void save(SkyPlayer player) {
    Object[] values = {
      player.getIslandId() != null ? player.getIslandId().toString() : null,
      player.getLastIsland() != null ? player.getLastIsland().toString() : null,
      player.getDeaths(),
      player.getResets(),
      player.getTotalOnlineTime(),
      player.getLastLogin(),
      player.getLastLogout(),
      player.isAutoPickup(),
      player.getLocale(),
      JSON.toJson(player.getAddonData()),
      player.getUuid().toString()
    };
    try (Connection conn = source.getConnection()) {
      conn.setAutoCommit(false);
      try {
        int changed;
        try (PreparedStatement ps =
            conn.prepareStatement(
                "UPDATE "
                    + table
                    + " SET island_id=?,last_island=?,deaths=?,resets=?,total_online=?,last_login=?,last_logout=?,auto_pickup=?,locale=?,addon_data=?"
                    + " WHERE uuid=?")) {
          bind(ps, values);
          changed = ps.executeUpdate();
        }
        boolean exists = changed > 0;
        if (!exists)
          try (PreparedStatement ps =
              conn.prepareStatement("SELECT uuid FROM " + table + " WHERE uuid=?")) {
            ps.setString(1, player.getUuid().toString());
            try (ResultSet rs = ps.executeQuery()) {
              exists = rs.next();
            }
          }
        if (!exists)
          try (PreparedStatement ps =
              conn.prepareStatement(
                  "INSERT INTO "
                      + table
                      + "(island_id,last_island,deaths,resets,total_online,last_login,last_logout,auto_pickup,locale,addon_data,uuid)"
                      + " VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            bind(ps, values);
            ps.executeUpdate();
          }
        conn.commit();
      } catch (SQLException e) {
        conn.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new StorageException("保存玩家数据失败", e);
    }
  }

  private void bind(PreparedStatement ps, Object[] values) throws SQLException {
    for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
  }

  @Override
  public void delete(SkyPlayer player) {
    try (Connection conn = source.getConnection();
        PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table + " WHERE uuid=?")) {
      ps.setString(1, player.getUuid().toString());
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new StorageException("删除玩家数据失败", e);
    }
  }

  public Optional<SkyPlayer> findById(UUID uuid) {
    try (Connection conn = source.getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT * FROM " + table + " WHERE uuid=?")) {
      ps.setString(1, uuid.toString());
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) return Optional.empty();
        SkyPlayer player = new SkyPlayer(uuid);
        String island = rs.getString("island_id"), last = rs.getString("last_island");
        if (island != null) player.setIslandId(UUID.fromString(island));
        if (last != null) player.setLastIsland(UUID.fromString(last));
        player.setDeaths(rs.getInt("deaths"));
        player.setResets(rs.getInt("resets"));
        player.setTotalOnlineTime(rs.getLong("total_online"));
        player.setLastLogin(rs.getLong("last_login"));
        player.setLastLogout(rs.getLong("last_logout"));
        player.setAutoPickup(rs.getBoolean("auto_pickup"));
        player.setLocale(rs.getString("locale"));
        Map<String, String> data =
            JSON.fromJson(
                rs.getString("addon_data"), new TypeToken<Map<String, String>>() {}.getType());
        if (data != null) player.setAddonData(data);
        return Optional.of(player);
      }
    } catch (SQLException e) {
      throw new StorageException("查询玩家数据失败", e);
    }
  }
}
