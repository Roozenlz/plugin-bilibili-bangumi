package top.roozen.bangumi.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import run.halo.app.plugin.ReactiveSettingFetcher;
import top.roozen.bangumi.client.BilibiliApiException;
import top.roozen.bangumi.client.IBilibiliBangumiClient;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;
import top.roozen.bangumi.sqlite.BangumiDatabase;
import top.roozen.bangumi.sqlite.BangumiStore;

class BangumiSyncServiceTest {

    @TempDir
    Path tempDir;

    private BangumiDatabase database;
    private BangumiStore store;
    private IBilibiliBangumiClient client;
    private BangumiSyncService service;

    @BeforeEach
    void setUp() {
        database = new BangumiDatabase(tempDir.resolve("sync.sqlite"));
        store = new BangumiStore(database);
        client = Mockito.mock(IBilibiliBangumiClient.class);
        ReactiveSettingFetcher settings = Mockito.mock(ReactiveSettingFetcher.class);
        Mockito.when(settings.fetch(eq("base"), eq(Map.class)))
            .thenReturn(MonoHolder.map());
        service = new BangumiSyncService(client, settings, store);
    }

    @AfterEach
    void tearDown() {
        database.destroy();
    }

    static class MonoHolder {
        static reactor.core.publisher.Mono<Map> map() {
            Map<String, Object> m = new java.util.HashMap<>();
            m.put("vmid", "88704593");
            return reactor.core.publisher.Mono.just(m);
        }
    }

    private BilibiliApiResponse.DataNode node(int total, int from, int count, String prefix) {
        BilibiliApiResponse.DataNode n = new BilibiliApiResponse.DataNode();
        n.setTotal(total);
        List<BilibiliApiResponse.BilibiliBangumiItem> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            BilibiliApiResponse.BilibiliBangumiItem it = new BilibiliApiResponse.BilibiliBangumiItem();
            it.setMediaId(prefix + (from + i));
            it.setTitle("title-" + (from + i));
            it.setFollowStatus(2);
            list.add(it);
        }
        n.setList(list);
        return n;
    }

    @Test
    void exactPageCountWithoutExtraEmptyPage() {
        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 2) return reactor.core.publisher.Mono.just(node(0, 0, 0, "tv"));
            if (r.getPn() == 1) return reactor.core.publisher.Mono.just(node(60, 0, 30, "m"));
            if (r.getPn() == 2) return reactor.core.publisher.Mono.just(node(60, 30, 30, "m"));
            return reactor.core.publisher.Mono.error(new AssertionError("不应请求第 3 页"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(15));
        assertNotNull(report);
        assertTrue(report.allSuccess(), report.message());
        assertEquals(60, store.count(1, 0));

        ArgumentCaptor<BilibiliBangumiRequest> captor = ArgumentCaptor.forClass(BilibiliBangumiRequest.class);
        Mockito.verify(client, Mockito.times(3)).listBiliBangumiByPage(captor.capture());
        List<BilibiliBangumiRequest> animeReqs = captor.getAllValues().stream().filter(r -> r.getTypeNum() == 1).toList();
        assertEquals(2, animeReqs.size(), "total=60 只应请求 2 页，不能 +1 多请求空页");
    }

    @Test
    void partialPageFailurePreservesExistingSnapshotButSyncsOtherType() {
        store.replaceSnapshot(1, "old-vmid", List.of(
            top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("keep-1"),
            top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("keep-2")
        ));

        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 2) return reactor.core.publisher.Mono.just(node(1, 0, 1, "tv"));
            if (r.getPn() == 1) return reactor.core.publisher.Mono.just(node(90, 0, 30, "new"));
            return reactor.core.publisher.Mono.error(new BilibiliApiException("HTTP 412 risk control"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(15));
        assertNotNull(report);
        assertFalse(report.allSuccess());
        assertEquals(2, store.count(1, 0), "第 2 页失败时旧快照必须完整保留，绝不能清空");
        assertEquals("keep-1", store.list(1, 0, 0, 10).get(0).getSpec().getId());
        assertEquals(1, store.count(2, 0), "单个类型失败不应阻止其他类型正常同步");
        assertFalse(service.isSyncing(), "同步结束后应释放并发锁");
    }
}
