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
    private ReactiveSettingFetcher settings;
    private BangumiSyncService service;

    @BeforeEach
    void setUp() {
        database = new BangumiDatabase(tempDir.resolve("sync.sqlite"));
        store = new BangumiStore(database);
        client = Mockito.mock(IBilibiliBangumiClient.class);
        settings = Mockito.mock(ReactiveSettingFetcher.class);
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

    @Test
    void allowsClearingSnapshotOnlyWhenTotalIsZeroAndListIsEmpty() {
        store.replaceSnapshot(1, "old-vmid", List.of(
            top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("old-1")
        ));
        Mockito.when(client.listBiliBangumiByPage(any()))
            .thenReturn(reactor.core.publisher.Mono.just(node(0, 0, 0, "empty")));

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(report);
        assertTrue(report.allSuccess());
        assertEquals(0, store.count(1, 0), "明确 code=0, total=0, list=[] 时允许清空本地缓存");
    }

    @Test
    void rejectsEmptyListWhenTotalIsPositiveAndPreservesOldSnapshot() {
        store.replaceSnapshot(1, "old-vmid", List.of(
            top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("keep-1")
        ));
        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 2) return reactor.core.publisher.Mono.just(node(0, 0, 0, "tv"));
            return reactor.core.publisher.Mono.just(node(15, 0, 0, "broken"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(report);
        assertFalse(report.allSuccess());
        assertEquals(1, store.count(1, 0), "total>0 但解析列表为空时必须保留旧缓存");
        assertTrue(report.message().contains("保留原有本地缓存"));
    }

    @Test
    void rejectsSeverelyIncompletePagesAndPreservesExistingSnapshot() {
        List<Bangumi> oldItems = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            oldItems.add(top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("keep-" + i));
        }
        store.replaceSnapshot(1, "old-vmid", oldItems);

        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 2) return reactor.core.publisher.Mono.just(node(0, 0, 0, "tv"));
            if (r.getPn() == 1) return reactor.core.publisher.Mono.just(node(100, 0, 30, "new"));
            return reactor.core.publisher.Mono.just(node(100, 0, 0, "new"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(report);
        assertFalse(report.allSuccess(), "total=100 但后续页为空只抓到 30 条时必须中止替换");
        assertEquals(BilibiliApiException.ErrorKind.TRANSIENT.name(), report.outcomes().get(0).errorKind());
        assertTrue(report.message().contains("保留原有本地缓存"), report.message());
        assertEquals(50, store.count(1, 0), "明显缺页时旧快照不得被部分结果覆盖");
        assertEquals("keep-0", store.list(1, 0, 0, 10).get(0).getSpec().getId());
    }

    @Test
    void rejectsTruncatedSnapshotWhenExceedingMaxPages() {
        store.replaceSnapshot(1, "old-vmid", List.of(
            top.roozen.bangumi.sqlite.BangumiStoreTestFixtures.oldItem("keep-1")
        ));
        int oversizedTotal = BangumiSyncService.MAX_PAGES * BangumiSyncService.PAGE_SIZE + 1;
        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 2) return reactor.core.publisher.Mono.just(node(0, 0, 0, "tv"));
            return reactor.core.publisher.Mono.just(node(oversizedTotal, 0, 30, "big"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(report);
        assertFalse(report.allSuccess());
        assertEquals(1, store.count(1, 0), "超过 MAX_PAGES 截断时必须保留旧缓存");
        assertTrue(report.message().contains("分页上限"));
        Mockito.verify(client, Mockito.times(2)).listBiliBangumiByPage(any());
    }

    @Test
    void failsClosedWhenVmidIsMissingOrNonNumericWithoutCallingClient() {
        Mockito.when(settings.fetch(eq("base"), eq(Map.class)))
            .thenReturn(reactor.core.publisher.Mono.just(Map.of("vmid", "  ")));
        BangumiSyncService.SyncReport blankReport = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(blankReport);
        assertTrue(blankReport.triggered());
        assertFalse(blankReport.allSuccess());
        assertTrue(blankReport.message().contains("UID"));
        Mockito.verifyNoInteractions(client);

        Mockito.when(settings.fetch(eq("base"), eq(Map.class)))
            .thenReturn(reactor.core.publisher.Mono.just(Map.of("vmid", "abc123")));
        BangumiSyncService.SyncReport invalidReport = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(invalidReport);
        assertTrue(invalidReport.triggered());
        assertFalse(invalidReport.allSuccess());
        assertEquals(BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name(), invalidReport.outcomes().get(0).errorKind());
        Mockito.verifyNoInteractions(client);
    }

    @Test
    void surfacesSanitizedChineseMessagesForPrivacyAndRateLimitErrors() {
        Mockito.when(client.listBiliBangumiByPage(any())).thenAnswer(inv -> {
            BilibiliBangumiRequest r = inv.getArgument(0);
            if (r.getTypeNum() == 1) {
                return reactor.core.publisher.Mono.error(new BilibiliApiException(
                    BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR, 53013, null, "internal raw detail"));
            }
            return reactor.core.publisher.Mono.error(new BilibiliApiException(
                BilibiliApiException.ErrorKind.RATE_LIMITED, -352, null, "risk raw secret"));
        });

        BangumiSyncService.SyncReport report = service.syncAll().block(Duration.ofSeconds(10));
        assertNotNull(report);
        assertFalse(report.allSuccess());
        assertTrue(report.outcomes().get(0).message().contains("53013"));
        assertTrue(report.outcomes().get(0).message().contains("隐私"));
        assertFalse(report.outcomes().get(0).message().contains("internal raw detail"));
        assertTrue(report.outcomes().get(1).message().contains("-352"));
        assertTrue(report.outcomes().get(1).message().contains("风控"));
        assertFalse(report.outcomes().get(1).message().contains("risk raw secret"));
    }
}
