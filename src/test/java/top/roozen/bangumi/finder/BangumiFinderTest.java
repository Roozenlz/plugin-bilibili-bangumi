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
import top.roozen.bangumi.model.BangumiListResult;
import top.roozen.bangumi.sqlite.BangumiDatabase;
import top.roozen.bangumi.sqlite.BangumiStore;

class BangumiFinderTest {

    @TempDir
    Path tempDir;

    private BangumiDatabase database;
    private BangumiFinder finder;

    @BeforeEach
    void setUp() {
        database = new BangumiDatabase(tempDir.resolve("finder.sqlite"));
        BangumiStore store = new BangumiStore(database);
        List<Bangumi> items = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Bangumi b = new Bangumi();
            Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
            s.setId("id-" + i);
            s.setTitle("番剧" + i);
            s.setTypeNum(1);
            s.setStatus(i % 2 == 0 ? 2 : 3);
            b.setSpec(s);
            items.add(b);
        }
        store.replaceSnapshot(1, "u", items);
        finder = new BangumiFinder(new top.roozen.bangumi.service.BangumiQueryService(store));
    }

    @AfterEach
    void tearDown() { database.destroy(); }

    @Test
    void finderReadsLocalStoreWithTypeStatusAndPageSemantics() {
        assertEquals(12, finder.getBiliDataAll(1, 0).size());
        assertEquals(6, finder.getDataTotal(1, 2));
        List<Bangumi> watching = finder.getBiliData(1, 2, 4, 1);
        assertEquals(4, watching.size());
        assertTrue(watching.stream().allMatch(b -> b.getSpec().getStatus() == 2));
        assertEquals(0, finder.getDataTotal(1, 1), "无对应状态返回 0，不回退到远端全量");

        BangumiListResult p2 = finder.list(Map.of("page", 2, "size", 5, "typeNum", 1, "status", 0)).block();
        assertNotNull(p2);
        assertEquals(5, p2.getItems().size());
        assertEquals("id-5", p2.getItems().get(0).getSpec().getId());
        assertTrue(p2.hasNext());
        BangumiListResult res = finder.list(Map.of("page", 3, "size", 5, "typeNum", 1, "status", 0)).block();
        assertNotNull(res);
        assertEquals(12, res.getTotal());
        assertEquals(2, res.getItems().size());
        assertEquals("id-10", res.getItems().get(0).getSpec().getId());
        assertNotNull(res.getItems().get(0).getMetadata(), "兼容旧主题访问 bangumi.metadata.name");
        assertNotNull(res.getItems().get(0).getMetadata().getName());
        assertFalse(res.hasNext());
    }
}
