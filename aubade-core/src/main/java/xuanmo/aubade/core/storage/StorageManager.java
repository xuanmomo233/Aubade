package xuanmo.aubade.core.storage;

import java.sql.*;
import java.util.List;
import java.util.logging.Logger;
import javax.sql.DataSource;
import xuanmo.arcartxsuite.api.storage.AbstractModuleRepository;
import xuanmo.arcartxsuite.api.storage.StorageDescriptor;

/** Aubade schema and transactions. The lifecycle manager owns the standalone pool. */
public class StorageManager extends AbstractModuleRepository {
  private final String prefix;

  public StorageManager(
      DataSource source, java.io.File folder, StorageDescriptor descriptor, Logger logger) {
    super("AXS-Aubade", source, descriptor, folder, logger);
    prefix = validatePrefix(descriptor.tablePrefix());
  }

  public static String validatePrefix(String value) {
    String prefix = value == null || value.isBlank() ? "aubade_" : value;
    if (!prefix.endsWith("_")) prefix += "_";
    if (!prefix.matches("[A-Za-z][A-Za-z0-9_]{0,39}"))
      throw new IllegalArgumentException("非法 Aubade 表前缀");
    return prefix;
  }

  public String prefix() {
    return prefix;
  }

  public void init() {
    try {
      initialize();
    } catch (SQLException e) {
      throw new StorageException("初始化 Aubade 数据库失败", e);
    }
  }

  @Override
  protected void onInitialize(Connection conn) throws SQLException {
    initializeSchema(conn, prefix);
  }

  public static void initializeSchema(Connection conn, String prefix) throws SQLException {
    prefix = validatePrefix(prefix);
    try (Statement s = conn.createStatement()) {
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "schema_version(version INT PRIMARY KEY, applied_at BIGINT)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "islands(id VARCHAR(36) PRIMARY KEY,owner VARCHAR(36) NOT NULL,name"
              + " VARCHAR(64),description VARCHAR(256),world VARCHAR(64) NOT NULL,center_x DOUBLE"
              + " NOT NULL,center_y DOUBLE NOT NULL,center_z DOUBLE NOT NULL,protection_range INT"
              + " DEFAULT 50,`range` INT DEFAULT 100,game_mode VARCHAR(32) NOT NULL,locked BOOLEAN"
              + " DEFAULT FALSE,purge_protected BOOLEAN DEFAULT FALSE,flags TEXT,meta"
              + " TEXT,created_at BIGINT,last_login BIGINT,state TEXT,revision BIGINT NOT NULL"
              + " DEFAULT 0)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "members(island_id VARCHAR(36) NOT NULL,player_uuid VARCHAR(36) NOT NULL,role"
              + " VARCHAR(16) DEFAULT 'MEMBER',trust_level INT DEFAULT 0,joined_at BIGINT,PRIMARY"
              + " KEY(island_id,player_uuid))");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "bans(island_id VARCHAR(36) NOT NULL,player_uuid VARCHAR(36) NOT NULL,banned_by"
              + " VARCHAR(36),reason VARCHAR(256),banned_at BIGINT,PRIMARY"
              + " KEY(island_id,player_uuid))");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "trusts(island_id VARCHAR(36) NOT NULL,player_uuid VARCHAR(36) NOT NULL,trusted_at"
              + " BIGINT,PRIMARY KEY(island_id,player_uuid))");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "players(uuid VARCHAR(36) PRIMARY KEY,island_id VARCHAR(36),last_island"
              + " VARCHAR(36),deaths INT DEFAULT 0,resets INT DEFAULT 0,total_online BIGINT DEFAULT"
              + " 0,last_login BIGINT,last_logout BIGINT,auto_pickup BOOLEAN DEFAULT FALSE,locale"
              + " VARCHAR(16) DEFAULT 'zh_cn',addon_data TEXT)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS "
              + prefix
              + "pending(player_uuid VARCHAR(36) PRIMARY KEY,island_id VARCHAR(36) NOT"
              + " NULL,target_node VARCHAR(64) NOT NULL,nonce VARCHAR(36) NOT NULL,created_at"
              + " BIGINT NOT NULL,warp_name VARCHAR(64) DEFAULT '')");
    }
    ensureColumn(conn, prefix + "islands", "state", "TEXT");
    ensureColumn(conn, prefix + "islands", "revision", "BIGINT NOT NULL DEFAULT 0");
    ensureColumn(conn, prefix + "pending", "warp_name", "VARCHAR(64) DEFAULT ''");
    ensureIndex(conn, prefix + "islands", prefix + "owner_unique", "owner", true);
    ensureIndex(conn, prefix + "islands", prefix + "world_idx", "world", false);
    ensureIndex(conn, prefix + "islands", prefix + "public_idx", "locked,created_at,id", false);
  }

  private static boolean hasColumn(Connection conn, String table, String name) throws SQLException {
    try (ResultSet columns = conn.getMetaData().getColumns(null, null, table, null)) {
      while (columns.next())
        if (table.equalsIgnoreCase(columns.getString("TABLE_NAME"))
            && name.equalsIgnoreCase(columns.getString("COLUMN_NAME"))) return true;
    }
    return false;
  }

  private static void ensureColumn(Connection conn, String table, String name, String type)
      throws SQLException {
    if (hasColumn(conn, table, name)) return;
    try (Statement statement = conn.createStatement()) {
      statement.execute("ALTER TABLE " + table + " ADD COLUMN " + name + " " + type);
    } catch (SQLException error) {
      if (!hasColumn(conn, table, name)) throw error;
    }
  }

  private static boolean hasIndex(Connection conn, String table, String name) throws SQLException {
    try (ResultSet indexes = conn.getMetaData().getIndexInfo(null, null, table, false, false)) {
      while (indexes.next())
        if (name.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) return true;
    }
    return false;
  }

  private static void ensureIndex(
      Connection conn, String table, String name, String columns, boolean unique)
      throws SQLException {
    if (hasIndex(conn, table, name)) return;
    try (Statement statement = conn.createStatement()) {
      statement.execute(
          "CREATE "
              + (unique ? "UNIQUE " : "")
              + "INDEX "
              + name
              + " ON "
              + table
              + "("
              + columns
              + ")");
    } catch (SQLException error) {
      if (!hasIndex(conn, table, name)) throw error;
    }
  }

  @Override
  protected List<String> playerDataTables() {
    return List.of(prefix + "players");
  }

  @Override
  protected String playerUuidColumn() {
    return "uuid";
  }

  @Override
  protected List<String> allTables() {
    return List.of(
        prefix + "schema_version",
        prefix + "islands",
        prefix + "members",
        prefix + "bans",
        prefix + "trusts",
        prefix + "players",
        prefix + "pending");
  }

  public DataSource getDataSource() {
    return dataSource();
  }

  public void execute(String sql) {
    try (Connection conn = getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute(sql);
    } catch (SQLException e) {
      throw new StorageException("执行 Aubade SQL 失败", e);
    }
  }
}
