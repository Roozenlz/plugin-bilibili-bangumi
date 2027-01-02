package top.roozen.bangumi.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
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
        assertThrows(NoSuchElementException.class, () -> store.saveMark(1, "not-exists", "9", "", false));
    }

    @Test
    void blankScoreAndRemarkNormalizeToNullOnWriteAndLegacyRead() throws Exception {
        Path dbFile = tempDir.resolve("bangumi.sqlite");
        store.replaceSnapshot(1, "u1", List.of(item("a", 1, 2, "A"), item("b", 1, 2, "B")));

        var saved = store.saveMark(1, "a", "   ", "", true);
        assertNull(saved.getMyScore());
        assertNull(saved.getMyRemark());
        assertTrue(saved.isHidden());

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement("SELECT my_score, my_remark FROM bangumi_user_marks WHERE type_num=1 AND media_id='a'");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertNull(rs.getString("my_score"), "写库时纯空格 myScore 应存为 SQL NULL");
            assertNull(rs.getString("my_remark"), "写库时空串 myRemark 应存为 SQL NULL");
        }

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO bangumi_user_marks(type_num, media_id, my_score, my_remark, hidden, updated_at) VALUES(1, 'b', '', '   ', 0, 1)")) {
            ps.executeUpdate();
        }

        Bangumi found = store.findById(1, "b");
        assertNotNull(found);
        assertNull(found.getSpec().getMyScore(), "读取历史空串 my_score 应归一化为 null");
        assertNull(found.getSpec().getMyRemark(), "读取历史纯空格 my_remark 应归一化为 null");

        var adminPage = store.listAdmin(1, 0, "visible", "default", "", 0, 20);
        assertEquals(1, adminPage.total());
        assertNull(adminPage.items().get(0).getMyScore());
        assertNull(adminPage.items().get(0).getMyRemark());
    }

    @Test
    void normalizesAndCountsOutOfRangeFollowStatusesConsistently() throws Exception {
        Bangumi invalidStatus = item("bad", 1, 99, "Bad");
        Bangumi wishStatus = item("wish", 1, 1, "Wish");
        Bangumi watchingStatus = item("ok", 1, 2, "Ok");
        store.replaceSnapshot(1, "u1", List.of(invalidStatus, wishStatus, watchingStatus));

        assertEquals(2, store.findById(1, "bad").getSpec().getStatus());
        assertEquals(3, store.count(1, 0));
        var initialCounts = store.statusCounts();
        assertEquals(3, initialCounts.animeTotal());
        assertEquals(0, initialCounts.get(1, 0));
        assertEquals(1, initialCounts.get(1, 1));
        assertEquals(2, initialCounts.get(1, 2));
        assertEquals(0, initialCounts.get(1, 3));
        assertEquals(initialCounts.animeTotal(),
            initialCounts.get(1, 1) + initialCounts.get(1, 2) + initialCounts.get(1, 3));

        // 模拟历史遗留直接写入越界 follow_status=77 与 follow_status=0 的行
        Path dbFile = tempDir.resolve("bangumi.sqlite");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO bangumi_items(type_num, media_id, title, follow_status, sort_order, updated_at) VALUES(1, ?, ?, ?, ?, 1)")) {
            ps.setString(1, "legacy-77");
            ps.setString(2, "Legacy77");
            ps.setInt(3, 77);
            ps.setInt(4, 9);
            ps.executeUpdate();
            ps.setString(1, "legacy-0");
            ps.setString(2, "Legacy0");
            ps.setInt(3, 0);
            ps.setInt(4, 10);
            ps.executeUpdate();
        }

        assertEquals(2, store.findById(1, "legacy-77").getSpec().getStatus());
        assertEquals(2, store.findById(1, "legacy-0").getSpec().getStatus());

        var c = store.statusCounts();
        assertEquals(5, store.count(1, 0));
        assertEquals(store.count(1, 0), c.animeTotal(), "全部统计必须等于 count(1, 0)");
        assertEquals(0, c.get(1, 0), "bucket[0] 恒为 0");
        assertEquals(c.animeTotal(), c.get(1, 1) + c.get(1, 2) + c.get(1, 3),
            "三子状态之和必须严格等于全部");
        assertEquals(4, c.get(1, 2));
        assertEquals(c.get(1, 2), store.count(1, 2));
        assertEquals(4, store.list(1, 2, 0, 10).size());
        assertEquals(4, store.listAdmin(1, 2, "all", "default", "", 0, 10).total());
        assertTrue(store.listAdmin(1, 2, "all", "default", "", 0, 10).items().stream()
            .allMatch(it -> it.getStatus() == 2));
        assertEquals(4, store.adminStats().watchingTotal());
    }
}
