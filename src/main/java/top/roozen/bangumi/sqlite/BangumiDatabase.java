package top.roozen.bangumi.sqlite;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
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
    static final int MAX_READ_CONNECTIONS = 4;
    static final long DEFAULT_RECONNECT_COOLDOWN_MS = 10_000L;
    private static final long SHUTDOWN_WAIT_MS = 5_000L;

    private static int liveDatabaseComponents;

    private final Path dbPath;
    private final LongSupplier clock;
    private final long reconnectCooldownMs;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final Object stateLock = new Object();
    private final ArrayDeque<Connection> readPool = new ArrayDeque<>(MAX_READ_CONNECTIONS);

    private Connection writeConnection;
    private int openReadConnections;
    private int inFlightOps;
    private volatile boolean available;
    private volatile boolean closed;
    private long lastConnectAttemptAt = Long.MIN_VALUE / 2;
    private boolean driverLeaseHeld;

    @Autowired
    public BangumiDatabase(PluginsRootGetter pluginsRootGetter) {
        this(resolveDbPath(pluginsRootGetter));
    }

    public BangumiDatabase(Path dbPath) {
        this(dbPath, System::currentTimeMillis, DEFAULT_RECONNECT_COOLDOWN_MS);
    }

    BangumiDatabase(Path dbPath, LongSupplier clock, long reconnectCooldownMs) {
        this.dbPath = dbPath;
        this.clock = clock;
        this.reconnectCooldownMs = Math.max(0L, reconnectCooldownMs);
        tryInitialize(true);
    }

    private static Path resolveDbPath(PluginsRootGetter getter) {
        return getter.get().resolve(PLUGIN_DIR).resolve(DB_NAME);
    }

    public boolean isAvailable() {
        return !closed && available && writeConnection != null;
    }

    /** 只读查询入口：使用独立有界只读连接池，与写事务锁完全解耦（依赖 SQLite WAL 并发读）。 */
    public <T> T execute(SqlCallback<T> callback) {
        enterOperation();
        Connection conn = null;
        boolean discard = false;
        try {
            conn = borrowReadConnection();
            return callback.apply(conn);
        } catch (SQLException e) {
            if (isConnectionBroken(e)) {
                discard = true;
            }
            throw new IllegalStateException("Bangumi database operation failed", e);
        } finally {
            if (conn != null) {
                returnReadConnection(conn, discard);
            }
            exitOperation();
        }
    }

    /** 写事务入口：维持单写连接与独立 writeLock，不阻塞并发只读查询。 */
    public <T> T inTransaction(SqlCallback<T> callback) {
        enterOperation();
        writeLock.lock();
        try {
            Connection conn = getWriteConnectionLocked();
            boolean autoCommit;
            try {
                autoCommit = conn.getAutoCommit();
                conn.setAutoCommit(false);
            } catch (SQLException e) {
                if (isConnectionBroken(e)) {
                    resetWriteConnectionLocked();
                }
                throw new IllegalStateException("Cannot begin Bangumi transaction", e);
            }
            try {
                T result = callback.apply(conn);
                conn.commit();
                conn.setAutoCommit(autoCommit);
                return result;
            } catch (SQLException e) {
                if (!rollbackAndRestoreAutoCommit(conn, autoCommit, e) || isConnectionBroken(e)) {
                    resetWriteConnectionLocked();
                }
                throw new IllegalStateException("Bangumi transaction rolled back", e);
            } catch (RuntimeException e) {
                if (!rollbackAndRestoreAutoCommit(conn, autoCommit, e)) {
                    resetWriteConnectionLocked();
                }
                throw e;
            } catch (Error e) {
                if (!rollbackAndRestoreAutoCommit(conn, autoCommit, e)) {
                    resetWriteConnectionLocked();
                }
                throw e;
            }
        } finally {
            writeLock.unlock();
            exitOperation();
        }
    }

    private void enterOperation() {
        boolean needReconnect = false;
        synchronized (stateLock) {
            if (closed) {
                throw new StorageUnavailableException("Bangumi storage is shutting down.");
            }
            if (available && writeConnection != null) {
                inFlightOps++;
                return;
            }
            long now = clock.getAsLong();
            if (now - lastConnectAttemptAt < reconnectCooldownMs) {
                throw new StorageUnavailableException("Bangumi storage is temporarily unavailable; reconnect cooling down.");
            }
            lastConnectAttemptAt = now;
            inFlightOps++;
            needReconnect = true;
        }
        if (needReconnect) {
            if (!tryInitialize(false)) {
                exitOperation();
                throw new StorageUnavailableException("Bangumi storage is temporarily unavailable; failed to reconnect.");
            }
        }
    }

    private void exitOperation() {
        synchronized (stateLock) {
            if (inFlightOps > 0) {
                inFlightOps--;
            }
            if (inFlightOps == 0) {
                stateLock.notifyAll();
            }
        }
    }

    private boolean tryInitialize(boolean initial) {
        writeLock.lock();
        try {
            synchronized (stateLock) {
                if (closed) {
                    return false;
                }
                if (available && writeConnection != null) {
                    return true;
                }
                if (initial) {
                    lastConnectAttemptAt = clock.getAsLong();
                }
            }
            Connection opened = null;
            try {
                acquireDriverLeaseIfNeeded();
                Files.createDirectories(dbPath.getParent());
                opened = openWriteConnection(dbPath);
                Connection stale;
                List<Connection> idleToClose;
                synchronized (stateLock) {
                    if (closed) {
                        closeQuietly(opened);
                        return false;
                    }
                    stale = writeConnection;
                    writeConnection = opened;
                    opened = null;
                    idleToClose = drainIdleReadPoolLocked();
                    available = true;
                    stateLock.notifyAll();
                }
                closeQuietly(stale);
                for (Connection c : idleToClose) {
                    closeQuietly(c);
                }
                if (!initial) {
                    log.info("[Bangumi] SQLite 存储已自动重连恢复: {}", dbPath);
                }
                return true;
            } catch (Exception e) {
                closeQuietly(opened);
                synchronized (stateLock) {
                    available = false;
                }
                releaseDriverLeaseIfIdleAndUnused();
                if (initial) {
                    log.error("[Bangumi] SQLite storage could not start at {}", dbPath, e);
                } else {
                    log.warn("[Bangumi] SQLite 存储重连失败 {}: {}", dbPath, e.toString());
                }
                return false;
            }
        } finally {
            writeLock.unlock();
        }
    }

    private Connection getWriteConnectionLocked() {
        Connection conn;
        synchronized (stateLock) {
            if (closed) {
                throw new StorageUnavailableException("Bangumi storage is shutting down.");
            }
            conn = writeConnection;
        }
        if (conn == null || isClosedQuietly(conn)) {
            resetWriteConnectionLocked();
            throw new StorageUnavailableException("Bangumi write connection is closed.");
        }
        return conn;
    }

    private void resetWriteConnectionLocked() {
        Connection stale;
        List<Connection> idleToClose;
        synchronized (stateLock) {
            stale = writeConnection;
            writeConnection = null;
            available = false;
            idleToClose = drainIdleReadPoolLocked();
        }
        closeQuietly(stale);
        for (Connection c : idleToClose) {
            closeQuietly(c);
        }
    }

    private void markUnavailable() {
        synchronized (stateLock) {
            available = false;
        }
    }

    private Connection borrowReadConnection() throws SQLException {
        long deadline = System.currentTimeMillis() + BUSY_TIMEOUT_MILLIS;
        while (true) {
            Connection candidate = null;
            boolean shouldOpenNew = false;
            synchronized (stateLock) {
                if (closed) {
                    throw new StorageUnavailableException("Bangumi storage is shutting down.");
                }
                if (!readPool.isEmpty()) {
                    candidate = readPool.removeFirst();
                } else if (openReadConnections < MAX_READ_CONNECTIONS) {
                    openReadConnections++;
                    shouldOpenNew = true;
                } else {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) {
                        throw new StorageUnavailableException("Bangumi read connection pool exhausted.");
                    }
                    try {
                        stateLock.wait(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new StorageUnavailableException("Interrupted while waiting for Bangumi read connection.");
                    }
                    continue;
                }
            }
            if (candidate != null) {
                if (!isClosedQuietly(candidate)) {
                    return candidate;
                }
                closeQuietly(candidate);
                synchronized (stateLock) {
                    openReadConnections = Math.max(0, openReadConnections - 1);
                    stateLock.notifyAll();
                }
                continue;
            }
            if (shouldOpenNew) {
                try {
                    return openReadConnection(dbPath);
                } catch (SQLException e) {
                    synchronized (stateLock) {
                        openReadConnections = Math.max(0, openReadConnections - 1);
                        stateLock.notifyAll();
                    }
                    throw e;
                }
            }
        }
    }

    private void returnReadConnection(Connection conn, boolean discard) {
        boolean closeNow = discard || isClosedQuietly(conn);
        synchronized (stateLock) {
            if (!closeNow && !closed && available && readPool.size() < MAX_READ_CONNECTIONS) {
                readPool.addLast(conn);
                stateLock.notifyAll();
                return;
            }
            openReadConnections = Math.max(0, openReadConnections - 1);
            stateLock.notifyAll();
        }
        closeQuietly(conn);
    }

    private List<Connection> drainIdleReadPoolLocked() {
        List<Connection> drained = new ArrayList<>(readPool);
        openReadConnections = Math.max(0, openReadConnections - drained.size());
        readPool.clear();
        stateLock.notifyAll();
        return drained;
    }

    private static boolean rollbackAndRestoreAutoCommit(Connection conn, boolean autoCommit, Throwable cause) {
        boolean ok = true;
        try {
            conn.rollback();
        } catch (SQLException rollbackError) {
            cause.addSuppressed(rollbackError);
            ok = false;
        }
        try {
            conn.setAutoCommit(autoCommit);
        } catch (SQLException autoCommitError) {
            cause.addSuppressed(autoCommitError);
            ok = false;
        }
        try {
            if (isClosedQuietly(conn) || conn.getAutoCommit() != autoCommit) {
                ok = false;
            }
        } catch (SQLException checkError) {
            cause.addSuppressed(checkError);
            ok = false;
        }
        return ok;
    }

    @Override
    public void destroy() {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            available = false;
            stateLock.notifyAll();
            long deadline = System.currentTimeMillis() + SHUTDOWN_WAIT_MS;
            while (inFlightOps > 0) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    log.warn("[Bangumi] SQLite 关闭等待超时，仍有 {} 个在途操作未完成", inFlightOps);
                    break;
                }
                try {
                    stateLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        boolean writeLockAcquired = false;
        try {
            writeLockAcquired = writeLock.tryLock(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!writeLockAcquired) {
            log.warn("[Bangumi] SQLite 关闭获取写锁超时（2s），继续执行安全的连接关闭流程");
        }

        Connection w;
        List<Connection> toClose;
        try {
            synchronized (stateLock) {
                w = writeConnection;
                writeConnection = null;
                toClose = drainIdleReadPoolLocked();
            }
            closeQuietly(w);
        } finally {
            if (writeLockAcquired) {
                writeLock.unlock();
            }
        }
        for (Connection c : toClose) {
            closeQuietly(c);
        }
        releaseDriverLease();
    }

    /** 仅用于测试：模拟运行期写连接意外断开并进入重连冷却。 */
    void breakWriteConnectionForTest() {
        writeLock.lock();
        try {
            Connection stale;
            List<Connection> idleToClose;
            synchronized (stateLock) {
                stale = writeConnection;
                writeConnection = null;
                available = false;
                lastConnectAttemptAt = clock.getAsLong();
                idleToClose = drainIdleReadPoolLocked();
            }
            closeQuietly(stale);
            for (Connection c : idleToClose) {
                closeQuietly(c);
            }
        } finally {
            writeLock.unlock();
        }
    }

    /** 仅用于测试：返回当前已打开的只读连接总数。 */
    int openReadConnectionCountForTest() {
        synchronized (stateLock) {
            return openReadConnections;
        }
    }

    /** 仅用于测试：返回当前空闲池中的只读连接数。 */
    int idleReadConnectionCountForTest() {
        synchronized (stateLock) {
            return readPool.size();
        }
    }

    private static Connection openWriteConnection(Path path) throws SQLException {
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

    private static Connection openReadConnection(Path path) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(BUSY_TIMEOUT_MILLIS);
        Connection result = config.createConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement st = result.createStatement()) {
            st.execute("PRAGMA query_only = ON");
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

    private static boolean isClosedQuietly(Connection c) {
        try {
            return c.isClosed();
        } catch (SQLException e) {
            return true;
        }
    }

    private static boolean isConnectionBroken(SQLException e) {
        if (e == null) return false;
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("closed") || msg.contains("database connection closed") || msg.contains("not open")) {
            return true;
        }
        if (e instanceof SQLiteException se && se.getResultCode() != null) {
            String code = se.getResultCode().name();
            return code.startsWith("SQLITE_CANTOPEN") || code.startsWith("SQLITE_NOTADB") || code.startsWith("SQLITE_IOERR");
        }
        return false;
    }

    private static void closeQuietly(Connection c) {
        if (c == null) return;
        try { c.close(); } catch (SQLException e) { log.warn("[Bangumi] Failed to close SQLite connection", e); }
    }

    private synchronized void acquireDriverLeaseIfNeeded() throws SQLException {
        if (driverLeaseHeld) return;
        synchronized (BangumiDatabase.class) {
            try {
                DriverManager.getDriver("jdbc:sqlite::memory:");
            } catch (SQLException ignored) {
                DriverManager.registerDriver(new JDBC());
            }
            liveDatabaseComponents++;
            driverLeaseHeld = true;
        }
    }

    private void releaseDriverLeaseIfIdleAndUnused() {
        synchronized (stateLock) {
            if (available || writeConnection != null || openReadConnections > 0) {
                return;
            }
        }
        releaseDriverLease();
    }

    private synchronized void releaseDriverLease() {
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
                        try { DriverManager.deregisterDriver(d); } catch (SQLException ignored) {}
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
