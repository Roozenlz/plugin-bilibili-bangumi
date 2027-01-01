package top.roozen.bangumi.sqlite;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Enumeration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.sqlite.JDBC;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteException;
import run.halo.app.plugin.PluginsRootGetter;

@Slf4j
@Component
public class BangumiDatabase implements DisposableBean {

    private static final String PLUGIN_DIR = "plugin-bilibili-bangumi";
    private static final String DB_NAME = "plugin-bilibili-bangumi.sqlite";
    private static final int BUSY_TIMEOUT_MILLIS = 5_000;
    private static final int MAX_BUSY_RETRIES = 2;
    private static int liveDatabaseComponents;

    private final Path dbPath;
    private Connection connection;
    private volatile boolean available;
    private boolean driverLeaseHeld;

    @Autowired
    public BangumiDatabase(PluginsRootGetter pluginsRootGetter) {
        this(resolveDbPath(pluginsRootGetter));
    }

    public BangumiDatabase(Path dbPath) {
        this.dbPath = dbPath;
        try {
            acquireDriverLease();
            driverLeaseHeld = true;
            Files.createDirectories(dbPath.getParent());
            this.connection = openConnection(dbPath);
            this.available = true;
        } catch (Exception e) {
            closeQuietly(connection);
            connection = null;
            available = false;
            releaseDriverLease();
            log.error("[Bangumi] SQLite storage could not start at {}", dbPath, e);
        }
    }

    private static Path resolveDbPath(PluginsRootGetter getter) {
        return getter.get().resolve(PLUGIN_DIR).resolve(DB_NAME);
    }

    public synchronized boolean isAvailable() {
        return available && connection != null;
    }

    public synchronized <T> T execute(SqlCallback<T> callback) {
        requireAvailable();
        int busyRetries = 0;
        while (true) {
            try {
                return callback.apply(connection);
            } catch (SQLException e) {
                if (isBusy(e) && busyRetries++ < MAX_BUSY_RETRIES) {
                    sleepBeforeRetry();
                    continue;
                }
                throw new IllegalStateException("Bangumi database operation failed", e);
            }
        }
    }

    public synchronized <T> T inTransaction(SqlCallback<T> callback) {
        requireAvailable();
        boolean autoCommit;
        try {
            autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot begin Bangumi transaction", e);
        }
        try {
            T result = callback.apply(connection);
            connection.commit();
            connection.setAutoCommit(autoCommit);
            return result;
        } catch (SQLException e) {
            rollbackQuietly(e);
            throw new IllegalStateException("Bangumi transaction rolled back", e);
        } catch (RuntimeException e) {
            rollbackQuietly(e);
            throw e;
        }
    }

    private void rollbackQuietly(Exception cause) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            cause.addSuppressed(rollbackError);
        }
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
        }
    }

    private void requireAvailable() {
        if (!isAvailable()) {
            throw new StorageUnavailableException("Bangumi storage is unavailable until the plugin restarts.");
        }
    }

    @Override
    public synchronized void destroy() {
        available = false;
        closeQuietly(connection);
        connection = null;
        releaseDriverLease();
    }

    private static Connection openConnection(Path path) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.setBusyTimeout(BUSY_TIMEOUT_MILLIS);
        Connection result = config.createConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try {
            createSchema(result);
            return result;
        } catch (SQLException e) {
            closeQuietly(result);
            throw e;
        }
    }

    private static void createSchema(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS bangumi_items (
                  type_num INTEGER NOT NULL,
                  media_id TEXT NOT NULL,
                  title TEXT,
                  type_name TEXT,
                  area TEXT,
                  cover TEXT,
                  total_count_text TEXT,
                  follow_text TEXT,
                  view_text TEXT,
                  danmaku_text TEXT,
                  coin_text TEXT,
                  score TEXT,
                  des TEXT,
                  url TEXT,
                  follow_status INTEGER NOT NULL DEFAULT 0,
                  sort_order INTEGER NOT NULL DEFAULT 0,
                  updated_at INTEGER NOT NULL,
                  PRIMARY KEY (type_num, media_id)
                )
                """);
            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_bangumi_items_type_status_order
                ON bangumi_items(type_num, follow_status, sort_order ASC)
                """);
            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_bangumi_items_type_order
                ON bangumi_items(type_num, sort_order ASC)
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS bangumi_user_marks (
                  type_num INTEGER NOT NULL,
                  media_id TEXT NOT NULL,
                  my_score TEXT,
                  my_remark TEXT,
                  hidden INTEGER NOT NULL DEFAULT 0,
                  updated_at INTEGER NOT NULL,
                  PRIMARY KEY (type_num, media_id)
                )
                """);
            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_bangumi_items_updated_at
                ON bangumi_items(updated_at DESC)
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS sync_meta (
                  type_num INTEGER PRIMARY KEY,
                  vmid TEXT,
                  last_sync_at INTEGER NOT NULL,
                  total INTEGER NOT NULL
                )
                """);
        }
    }

    private static boolean isBusy(SQLException e) {
        return e instanceof SQLiteException se &&
            (se.getResultCode().name().startsWith("SQLITE_BUSY") || se.getResultCode().name().startsWith("SQLITE_LOCKED"));
    }

    private static void sleepBeforeRetry() {
        try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void closeQuietly(Connection c) {
        if (c == null) return;
        try { c.close(); } catch (SQLException e) { log.warn("[Bangumi] Failed to close SQLite connection", e); }
    }

    private static synchronized void acquireDriverLease() throws SQLException {
        try {
            DriverManager.getDriver("jdbc:sqlite::memory:");
        } catch (SQLException ignored) {
            DriverManager.registerDriver(new JDBC());
        }
        liveDatabaseComponents++;
    }

    private void releaseDriverLease() {
        if (!driverLeaseHeld) return;
        driverLeaseHeld = false;
        synchronized (BangumiDatabase.class) {
            if (liveDatabaseComponents > 0) liveDatabaseComponents--;
            if (liveDatabaseComponents == 0) {
                ClassLoader cl = BangumiDatabase.class.getClassLoader();
                Enumeration<Driver> drivers = DriverManager.getDrivers();
                while (drivers.hasMoreElements()) {
                    Driver d = drivers.nextElement();
                    if (d.getClass().getClassLoader() == cl && JDBC.class.getName().equals(d.getClass().getName())) {
                        try { DriverManager.deregisterDriver(d); } catch (java.sql.SQLException ignored) {}
                    }
                }
            }
        }
    }

    @FunctionalInterface
    public interface SqlCallback<T> {
        T apply(Connection connection) throws SQLException;
    }
}
