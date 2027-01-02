package top.roozen.bangumi.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.roozen.bangumi.model.Bangumi;

class BangumiDatabaseConcurrencyTest {

    @TempDir
    Path tempDir;

    private static List<Bangumi> snapshot(String prefix, int count, int status) {
        List<Bangumi> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Bangumi b = new Bangumi();
            Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
            s.setId(prefix + "-" + i);
            s.setTitle(prefix + " #" + i);
            s.setTypeNum(1);
            s.setStatus(status);
            b.setSpec(s);
            list.add(b);
        }
        return list;
    }

    @Test
    void readersNeverBlockDuringActiveWriteTransactionAndSeeCompleteSnapshot() throws Exception {
        BangumiDatabase db = new BangumiDatabase(tempDir.resolve("wal.sqlite"));
        BangumiStore store = new BangumiStore(db);
        store.replaceSnapshot(1, "u", snapshot("A", 12, 2));

        CountDownLatch writerInTx = new CountDownLatch(1);
        CountDownLatch readerFinished = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> db.inTransaction(conn -> {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM bangumi_items WHERE type_num = 1")) {
                    del.executeUpdate();
                }
                writerInTx.countDown();
                try {
                    assertTrue(readerFinished.await(3, TimeUnit.SECONDS), "写事务持有期间读线程必须并发完成，不得被写锁阻塞");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
                try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO bangumi_items(type_num, media_id, title, follow_status, sort_order, updated_at) VALUES(1, 'B-0', 'B #0', 3, 0, 2)")) {
                    ins.executeUpdate();
                }
                return null;
            }));

            assertTrue(writerInTx.await(3, TimeUnit.SECONDS));
            long t0 = System.currentTimeMillis();
            List<Bangumi> seenDuringTx = store.list(1, 0, 0, 50);
            long elapsed = System.currentTimeMillis() - t0;
            readerFinished.countDown();

            assertEquals(12, seenDuringTx.size(), "WAL 快照隔离下写事务未提交前读应看到完整快照 A");
            assertTrue(seenDuringTx.stream().allMatch(b -> b.getSpec().getId().startsWith("A-")));
            assertTrue(elapsed < 1500, "读查询不应等待写事务，实测耗时 " + elapsed + "ms");

            writer.get(5, TimeUnit.SECONDS);
            assertEquals(1, store.count(1, 0));
            assertEquals("B-0", store.list(1, 0, 0, 10).get(0).getSpec().getId());
        } finally {
            pool.shutdownNow();
            db.destroy();
        }
        assertEquals(0, db.openReadConnectionCountForTest(), "destroy 后必须关闭全部只读连接");
        assertEquals(0, db.idleReadConnectionCountForTest());
        assertFalse(db.isAvailable());
    }

    @Test
    void concurrentReadersAndWritersExperienceZeroBusyAndNoPartialSnapshots() throws Exception {
        BangumiDatabase db = new BangumiDatabase(tempDir.resolve("concurrent.sqlite"));
        BangumiStore store = new BangumiStore(db);
        List<Bangumi> snapA = snapshot("A", 20, 2);
        List<Bangumi> snapB = snapshot("B", 35, 3);
        store.replaceSnapshot(1, "u", snapA);

        AtomicBoolean stop = new AtomicBoolean(false);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(7);
        try {
            Future<?> writer = pool.submit(() -> {
                try {
                    for (int i = 0; i < 20; i++) {
                        store.replaceSnapshot(1, "u", i % 2 == 0 ? snapB : snapA);
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    stop.set(true);
                }
            });

            List<Future<?>> readers = new ArrayList<>();
            for (int r = 0; r < 6; r++) {
                readers.add(pool.submit(() -> {
                    try {
                        while (!stop.get()) {
                            var slice = store.pageSlice(1, 0, 0, 100);
                            assertTrue(Set.of(20L, 35L).contains(slice.total()),
                                "不应读到半截快照，total=" + slice.total());
                            assertEquals(slice.total(), slice.items().size());
                            String prefix = slice.total() == 20L ? "A-" : "B-";
                            assertTrue(slice.items().stream().allMatch(b -> b.getSpec().getId().startsWith(prefix)));

                            var counts = store.statusCounts();
                            assertTrue(Set.of(20L, 35L).contains(counts.animeTotal()));
                            assertEquals(counts.animeTotal(),
                                counts.get(1, 1) + counts.get(1, 2) + counts.get(1, 3));
                            store.overview(5);
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    }
                }));
            }

            writer.get(10, TimeUnit.SECONDS);
            for (Future<?> f : readers) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertTrue(errors.isEmpty(), "并发读写不应报错: " + errors);
            assertTrue(db.openReadConnectionCountForTest() <= BangumiDatabase.MAX_READ_CONNECTIONS,
                "只读连接池必须有界");
        } finally {
            pool.shutdownNow();
            db.destroy();
        }
        assertEquals(0, db.openReadConnectionCountForTest());
        assertThrows(StorageUnavailableException.class, () -> store.count(1, 0));
    }

    @Test
    void reconnectsAfterCooldownWhenWriteConnectionBreaksAndWhenInitFails() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        BangumiDatabase db = new BangumiDatabase(tempDir.resolve("reconnect.sqlite"), clock::get, 5_000L);
        BangumiStore store = new BangumiStore(db);
        try {
            store.replaceSnapshot(1, "u", snapshot("A", 3, 2));
            assertEquals(3, store.count(1, 0));

            // 模拟写连接断开并进入冷却期
            db.breakWriteConnectionForTest();
            assertFalse(db.isAvailable());
            assertThrows(StorageUnavailableException.class, () -> store.count(1, 0),
                "冷却期内应快速失败，不反复重连");

            // 推进时钟越过冷却期，自动重连恢复
            clock.addAndGet(5_001L);
            assertEquals(3, store.count(1, 0), "冷却期结束后应自动重连恢复读取");
            assertTrue(db.isAvailable());
            store.replaceSnapshot(1, "u", snapshot("B", 4, 3));
            assertEquals(4, store.count(1, 0));
        } finally {
            db.destroy();
        }

        // 启动时路径不可创建（父路径是普通文件）应进入不可用状态，修复后过冷却可自动恢复
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not-a-dir");
        AtomicLong initClock = new AtomicLong(2_000_000L);
        BangumiDatabase failedInit = new BangumiDatabase(blocker.resolve("sub.sqlite"), initClock::get, 1_000L);
        try {
            assertFalse(failedInit.isAvailable());
            assertThrows(StorageUnavailableException.class, () -> failedInit.execute(conn -> 1));
            Files.delete(blocker);
            initClock.addAndGet(1_001L);
            assertEquals(Integer.valueOf(1), failedInit.execute(conn -> 1));
            assertTrue(failedInit.isAvailable());
        } finally {
            failedInit.destroy();
        }
    }
}
