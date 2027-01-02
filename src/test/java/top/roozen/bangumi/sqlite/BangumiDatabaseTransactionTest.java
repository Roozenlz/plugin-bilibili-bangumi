package top.roozen.bangumi.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.roozen.bangumi.model.Bangumi;

class BangumiDatabaseTransactionTest {

    @TempDir
    Path tempDir;

    private static Bangumi item(String id) {
        Bangumi b = new Bangumi();
        Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
        s.setId(id);
        s.setTitle("title-" + id);
        s.setTypeNum(1);
        s.setStatus(2);
        b.setSpec(s);
        return b;
    }

    @Test
    void errorInWriteCallbackRollsBackAndNextWriteSucceeds() {
        BangumiDatabase db = new BangumiDatabase(tempDir.resolve("error-rollback.sqlite"));
        BangumiStore store = new BangumiStore(db);
        try {
            store.replaceSnapshot(1, "u", List.of(item("keep")));

            AssertionError boom = assertThrows(AssertionError.class, () -> db.inTransaction(conn -> {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM bangumi_items")) {
                    del.executeUpdate();
                }
                throw new AssertionError("simulated fatal error");
            }));
            assertEquals("simulated fatal error", boom.getMessage());
            assertEquals(1, store.count(1, 0), "Error 后必须回滚未提交 DELETE");
            assertEquals("keep", store.list(1, 0, 0, 10).get(0).getSpec().getId());

            // 后续写事务必须正常执行（autoCommit 已恢复，写锁未死锁）
            store.replaceSnapshot(1, "u", List.of(item("after1"), item("after2")));
            assertEquals(2, store.count(1, 0));
            assertTrue(db.isAvailable(), "可恢复回滚的 Error 不应关闭健康的写连接");

            // RuntimeException 路径同样回滚
            assertThrows(IllegalStateException.class, () -> db.inTransaction(conn -> {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM bangumi_items")) {
                    del.executeUpdate();
                }
                throw new IllegalStateException("runtime boom");
            }));
            assertEquals(2, store.count(1, 0));
        } finally {
            db.destroy();
        }
    }

    @Test
    void unrecoverableRollbackResetsDirtyWriteConnectionSoNextTxReopensCleanly() throws Exception {
        Path dbPath = tempDir.resolve("dirty-reset.sqlite");
        BangumiDatabase db = new BangumiDatabase(dbPath, System::currentTimeMillis, 0L);
        db.inTransaction(c -> {
            c.createStatement().execute("CREATE TABLE IF NOT EXISTS tx_probe (id INTEGER PRIMARY KEY, val TEXT)");
            c.createStatement().execute("INSERT INTO tx_probe(id, val) VALUES(1, 'init')");
            return null;
        });
        AtomicReference<Connection> realRef = new AtomicReference<>();
        db.inTransaction(conn -> {
            realRef.set(conn);
            return null;
        });

        // 代理拦截 rollback 抛异常（模拟 SQLITE_FULL 下 rollback 失败），其他调用委托真实连接
        InvocationHandler handler = (proxy, method, args) -> {
            if ("rollback".equals(method.getName())) {
                throw new SQLException("simulated rollback failure");
            }
            if ("setAutoCommit".equals(method.getName()) && Boolean.TRUE.equals(args[0])) {
                throw new SQLException("simulated setAutoCommit(true) failure");
            }
            try {
                return method.invoke(realRef.get(), args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        };
        Connection proxyConn = (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, handler);

        java.lang.reflect.Field field = BangumiDatabase.class.getDeclaredField("writeConnection");
        field.setAccessible(true);
        Object originalConn = field.get(db);
        field.set(db, proxyConn);

        RuntimeException txErr = assertThrows(RuntimeException.class, () -> db.inTransaction(conn -> {
            conn.createStatement().executeUpdate("INSERT INTO tx_probe(id, val) VALUES(2, 'dirty')");
            throw new RuntimeException("abort tx");
        }));
        assertEquals("abort tx", txErr.getMessage());

        // rollback 失败时 writeConnection 字段应已被重置为 null（随后 enterOperation 触发受控重开）
        assertTrue(field.get(db) == null || field.get(db) != proxyConn,
            "rollback 失败的脏写连接绝不能留在 writeConnection 中被复用");
        assertNotSame(proxyConn, field.get(db));

        // 关闭真实旧连接（若已被 resetWriteConnectionLocked 关闭，close 幂等安全）
        ((Connection) originalConn).close();

        // 下一次操作走受控重开并正常写入，且上次未提交数据未残留
        assertEquals(Integer.valueOf(1), db.execute(c -> {
            try (var rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM tx_probe")) {
                rs.next();
                return Integer.valueOf(rs.getInt(1));
            }
        }), "脏事务写入应已随连接关闭回滚，不残留数据");
        db.inTransaction(c -> {
            c.createStatement().executeUpdate("INSERT INTO tx_probe(id, val) VALUES(3, 'clean')");
            return null;
        });
        assertEquals(Integer.valueOf(2), db.execute(c -> {
            try (var rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM tx_probe")) {
                rs.next();
                return Integer.valueOf(rs.getInt(1));
            }
        }));
        db.destroy();
    }

    @Test
    void listAdminNegativeOffsetDoesNotWrapOrReturnWrongPageAndSnapshotMethodsWork() {
        BangumiDatabase db = new BangumiDatabase(tempDir.resolve("store-offset.sqlite"));
        BangumiStore store = new BangumiStore(db);
        try {
            store.replaceSnapshot(1, "u", List.of(item("a"), item("b"), item("c")));
            // 负 offset 在 store 内被钳为 0，不会传给 SQLite 负数 OFFSET
            var neg = store.listAdmin(1, 0, "all", "default", "", -50, 2);
            assertEquals(3, neg.total());
            assertEquals(2, neg.items().size());
            assertEquals("a", neg.items().get(0).getId());

            // limit=0 只取 total 不取 items
            var metaOnly = store.listAdmin(1, 0, "all", "default", "", 0, 0);
            assertEquals(3, metaOnly.total());
            assertTrue(metaOnly.items().isEmpty());

            assertEquals(3, store.statusCounts().animeTotal());
            assertEquals(3, store.adminStats().total());
            assertEquals(3, store.adminStats().animeVisible());
        } finally {
            db.destroy();
        }
    }

    @Test
    void restoredLegacyModelPojoKeepsContract() {
        top.roozen.bangumi.model.BangumiListQuery q = top.roozen.bangumi.model.BangumiListQuery.builder()
            .page(2).size(30).typeNum(1).status(3).build();
        assertEquals(Integer.valueOf(2), q.getPage());
        assertEquals(Integer.valueOf(30), q.getSize());
        assertEquals(Integer.valueOf(1), q.getTypeNum());
        assertEquals(Integer.valueOf(3), q.getStatus());

        top.roozen.bangumi.request.BilibiliBangumiRequest req =
            top.roozen.bangumi.request.BilibiliBangumiRequest.builder().vmid("123").useWebp(true).build();
        assertTrue(req.isUseWebp());
        assertEquals("123", req.getVmid());
    }
}
