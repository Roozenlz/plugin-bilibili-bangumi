package top.roozen.bangumi.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.roozen.bangumi.model.Bangumi;

class BangumiStoreTest {

    @TempDir
    Path tempDir;

    private BangumiDatabase database;
    private BangumiStore store;

    @BeforeEach
    void setUp() {
        database = new BangumiDatabase(tempDir.resolve("bangumi.sqlite"));
        store = new BangumiStore(database);
    }

    @AfterEach
    void tearDown() {
        database.destroy();
    }

    static Bangumi item(String id, int typeNum, int status, String title) {
        Bangumi b = new Bangumi();
        Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
        s.setId(id);
        s.setTitle(title);
        s.setTypeNum(typeNum);
        s.setStatus(status);
        s.setCover("https://i0.hdslb.com/a.webp");
        b.setSpec(s);
        return b;
    }

    @Test
    void snapshotReplacesOnlyTargetTypeAndFiltersByStatus() {
        store.replaceSnapshot(1, "u1", List.of(item("a", 1, 1, "A"), item("b", 1, 2, "B"), item("c", 1, 3, "C")));
        store.replaceSnapshot(2, "u1", List.of(item("t1", 2, 2, "TV1"), item("t2", 2, 2, "TV2")));

        assertEquals(3, store.count(1, 0));
        assertEquals(1, store.count(1, 2));
        assertEquals(2, store.count(2, 0));

        store.replaceSnapshot(1, "u1", List.of(item("d", 1, 3, "D")));
        assertEquals(1, store.count(1, 0));
        assertEquals(1, store.count(1, 3));
        assertEquals(0, store.count(1, 2));
        assertEquals(2, store.count(2, 0), "替换追番不应影响追剧缓存");
        assertNotNull(store.lastSyncAt(1));
    }

    @Test
    void paginationPreservesBilibiliOrder() {
        List<Bangumi> items = new ArrayList<>();
        for (int i = 0; i < 12; i++) items.add(item("m" + i, 1, 0, "T" + i));
        store.replaceSnapshot(1, "u1", items);

        List<Bangumi> page2 = store.list(1, 0, 5, 5);
        assertEquals(5, page2.size());
        assertEquals("m5", page2.get(0).getSpec().getId());
        assertEquals("m9", page2.get(4).getSpec().getId());
    }

    @Test
    void userMarksSurviveRemoteSyncAndHiddenRemovesFromFinder() {
        store.replaceSnapshot(1, "u1", List.of(item("a", 1, 2, "进击的巨人"), item("b", 1, 2, "100% 纯享测试")));
        store.saveMark(1, "a", "9.9", "神作", true);
        store.saveMark(1, "b", "8.0", "还行", false);

        assertEquals(1, store.count(1, 0));
        assertEquals("b", store.listAll(1, 0).get(0).getSpec().getId());
        assertEquals(1, store.pageSlice(1, 0, 0, 10).total());
        assertEquals(1, store.overview(10).animeTotal());
        assertEquals(1, store.statusCounts().animeTotal());
        assertEquals("8.0", store.listAll(1, 0).get(0).getSpec().getMyScore());

        store.replaceSnapshot(1, "u1", List.of(item("a", 1, 3, "进击的巨人 最终季"), item("b", 1, 2, "100% 纯享测试"), item("c", 1, 1, "新番")));
        var hiddenAdmin = store.listAdmin(1, 0, "hidden", "default", "", 0, 20);
        assertEquals(1, hiddenAdmin.total());
        assertEquals("9.9", hiddenAdmin.items().get(0).getMyScore());
        assertEquals("神作", hiddenAdmin.items().get(0).getMyRemark());
        assertEquals(2, store.count(1, 0), "隐藏项在同步后仍不对前台可见，其余新同步项可见");

        var literalLike = store.listAdmin(1, 0, "all", "default", "100%", 0, 20);
        assertEquals(1, literalLike.total());
        assertEquals("b", literalLike.items().get(0).getId());

        store.saveMark(1, "a", "", "", false);
        assertEquals(3, store.count(1, 0));

        assertThrows(IllegalArgumentException.class, () -> store.saveMark(1, "a", "x".repeat(25), "", false));
        assertThrows(IllegalStateException.class, () -> store.saveMark(1, "not-exists", "9", "", false));
    }
}
