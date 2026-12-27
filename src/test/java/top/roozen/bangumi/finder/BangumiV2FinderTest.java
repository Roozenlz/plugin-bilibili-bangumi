package top.roozen.bangumi.finder;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.service.BangumiQueryService;
import top.roozen.bangumi.sqlite.BangumiDatabase;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.vo.BangumiItemVo;
import top.roozen.bangumi.vo.BangumiPageVo;
import top.roozen.bangumi.vo.BangumiStatsVo;

class BangumiV2FinderTest {

    @TempDir
    Path tempDir;

    private BangumiDatabase database;
    private BangumiStore store;
    private BangumiV2Finder finder;

    @BeforeEach
    void setUp() {
        database = new BangumiDatabase(tempDir.resolve("v2.sqlite"));
        store = new BangumiStore(database);
        List<Bangumi> anime = new ArrayList<>();
        for (int i = 0; i < 20; i++) anime.add(item("a" + i, 1, i % 3 + 1, "追番" + i));
        List<Bangumi> tv = new ArrayList<>();
        for (int i = 0; i < 8; i++) tv.add(item("t" + i, 2, 2, "追剧" + i));
        store.replaceSnapshot(1, "u", anime);
        store.replaceSnapshot(2, "u", tv);
        finder = new top.roozen.bangumi.finder.impl.BangumiV2FinderImpl(new BangumiQueryService(store));
    }

    @AfterEach
    void tearDown() { database.destroy(); }

    private static Bangumi item(String id, int typeNum, int status, String title) {
        Bangumi b = new Bangumi();
        Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
        s.setId(id); s.setTitle(title); s.setTypeNum(typeNum); s.setStatus(status);
        s.setCover("https://i0.hdslb.com/x.webp");
        b.setSpec(s);
        return b;
    }

    @Test
    void overviewAndStatsServeDashboardWidgetsInOneShot() {
        var ov = finder.overview(5).block();
        assertNotNull(ov);
        assertTrue(ov.isReady());
        assertEquals(5, ov.getAnime().size());
        assertEquals(5, ov.getTv().size());
        assertEquals(20, ov.getAnimeTotal());
        assertEquals(8, ov.getTvTotal());
        assertNotNull(ov.getLastSyncAt());

        BangumiStatsVo st = finder.stats().block();
        assertNotNull(st);
        assertEquals(20, st.getAnimeTotal());
        assertEquals(8, st.getTvTotal());
        assertEquals(st.getAnimeWish() + st.getAnimeWatching() + st.getAnimeWatched(), 20);
        assertEquals(8, st.getStatusCount(2, 2));
        assertEquals(st.getTvWatching(), st.getStatusCount(2, 2));
    }

    @Test
    void neverThrowsOnInvalidThemeParametersAndClampsGracefully() {
        BangumiPageVo p = finder.list(Map.of("size", 0, "page", -9, "typeNum", "abc", "status", 99)).block();
        assertNotNull(p);
        assertEquals(1, p.getPage());
        assertEquals(1, p.getSize());
        assertEquals(1, p.getTypeNum());
        assertEquals(0, p.getStatus());
        assertEquals(20, p.getTotal());

        BangumiPageVo clamped = finder.list(1, 0, 1, 99999).block();
        assertNotNull(clamped);
        assertEquals(100, clamped.getSize());
        assertEquals(20, clamped.getItems().size());
    }

    @Test
    void flatItemVoAndPageUrlHelpersMatchThemeExpectations() {
        BangumiPageVo p = finder.list(1, 2, 1, 3).block();
        assertNotNull(p);
        assertEquals(7, p.getTotal(), "20 条按状态 2 过滤后为 7 条（索引1,4,7,10,13,16,19）");
        // i%3+1==2 的索引是 1,4,7,10,13,16,19 共 7 个
        assertEquals(7, p.getTotal());
        BangumiItemVo first = p.getItems().get(0);
        assertEquals("a1", first.getId());
        assertEquals("追番1", first.getTitle());
        assertEquals(2, first.getStatus());
        assertNull(p.getPrevUrl());
        assertTrue(p.getNextUrl().contains("/bangumis/page/2"));
        assertTrue(p.getNextUrl().contains("typeNum=1&status=2&size=3"));

        BangumiItemVo one = finder.get(1, "a1").block();
        assertNotNull(one);
        assertEquals("a1", one.getId());
        assertNull(finder.get(1, "missing").block());
        assertNull(finder.get(1, "").block());
        assertTrue(finder.hasData().block());
        assertTrue(finder.isAvailable());
        assertEquals(8, finder.listAll(2, 0).collectList().block().size());
    }

    @Test
    void legacyFinderStillKeepsStrict404AndExactSignatures() {
        BangumiFinder legacy = new BangumiFinder(new BangumiQueryService(store));
        assertEquals(20, legacy.getBiliDataAll(1, 0).size());
        assertEquals("追番0", legacy.getBiliDataAll(1, 0).get(0).getSpec().getTitle());
        assertNotNull(legacy.getBiliDataAll(1, 0).get(0).getMetadata());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            () -> legacy.list(Map.of("size", 0)).block(), "旧版 list 参数非法仍返回 404 行为以兼容旧调用方");
    }
}
