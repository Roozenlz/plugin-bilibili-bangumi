package top.roozen.bangumi.finder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.HandlerStrategies;
import org.springframework.web.reactive.function.server.RenderingResponse;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;
import run.halo.app.theme.TemplateNameResolver;
import top.roozen.bangumi.config.BangumiPluginConfig;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BangumiListResult;
import top.roozen.bangumi.service.BangumiQueryService;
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

    @Test
    void listMapReadsConfiguredPageSizeAndSetsSizeFromConfigSemantics() {
        List<Bangumi> items = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            Bangumi b = new Bangumi();
            Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
            s.setId("cfg-" + i);
            s.setTitle("番剧" + i);
            s.setTypeNum(1);
            s.setStatus(2);
            b.setSpec(s);
            items.add(b);
        }
        BangumiStore store = new BangumiStore(database);
        store.replaceSnapshot(1, "u", items);
        ReactiveSettingFetcher settingFetcher = mock(ReactiveSettingFetcher.class);
        when(settingFetcher.fetch("base", Map.class)).thenReturn(Mono.just(Map.of("pageSize", 20)));
        BangumiFinder configuredFinder = new BangumiFinder(new BangumiQueryService(store), settingFetcher);

        // 未传 size -> 读取配置 pageSize=20，且 nextUrl 不含 size
        BangumiListResult fromConfig = configuredFinder.list(Map.of("page", 1, "typeNum", 1, "status", 0)).block();
        assertNotNull(fromConfig);
        assertEquals(20, fromConfig.getSize());
        assertEquals(20, fromConfig.getItems().size());
        assertTrue(fromConfig.isSizeFromConfig());
        assertNotNull(fromConfig.getNextUrl());
        assertFalse(fromConfig.getNextUrl().contains("size="), "未显式传 size 时 nextUrl 不应携带 size 参数");

        // 传入空白 size -> 同样走配置 pageSize=20
        Map<String, Object> blankSize = new HashMap<>();
        blankSize.put("page", 2);
        blankSize.put("size", "   ");
        BangumiListResult fromBlank = configuredFinder.list(blankSize).block();
        assertNotNull(fromBlank);
        assertEquals(20, fromBlank.getSize());
        assertTrue(fromBlank.isSizeFromConfig());
        assertFalse(fromBlank.getPrevUrl().contains("size="));
        assertFalse(fromBlank.getNextUrl().contains("size="));

        // 显式传 size=24 -> sizeFromConfig=false，nextUrl 保留 size=24
        BangumiListResult explicit = configuredFinder.list(Map.of("page", 1, "size", 24, "typeNum", 1, "status", 0)).block();
        assertNotNull(explicit);
        assertEquals(24, explicit.getSize());
        assertEquals(24, explicit.getItems().size());
        assertFalse(explicit.isSizeFromConfig());
        assertEquals("/bangumis/page/2?typeNum=1&status=0&size=24", explicit.getNextUrl());
    }

    @Test
    void routePreservesExplicitSizeAndOmitsConfiguredSizeInPaginationUrls() throws Exception {
        List<Bangumi> items = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            Bangumi b = new Bangumi();
            Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
            s.setId("rt-" + i);
            s.setTitle("番剧" + i);
            s.setTypeNum(1);
            s.setStatus(2);
            b.setSpec(s);
            items.add(b);
        }
        BangumiStore store = new BangumiStore(database);
        store.replaceSnapshot(1, "u", items);
        ReactiveSettingFetcher settingFetcher = mock(ReactiveSettingFetcher.class);
        when(settingFetcher.fetch("base", Map.class)).thenReturn(Mono.just(Map.of("pageSize", 20)));
        BangumiFinder configuredFinder = new BangumiFinder(new BangumiQueryService(store), settingFetcher);

        TemplateNameResolver templateNameResolver = mock(TemplateNameResolver.class);
        when(templateNameResolver.resolveTemplateNameOrDefault(any(), eq("bangumis")))
            .thenReturn(Mono.just("bangumis"));
        BangumiPluginConfig config = new BangumiPluginConfig(configuredFinder, settingFetcher, templateNameResolver);
        var routerMethod = BangumiPluginConfig.class.getDeclaredMethod("repoTemplateRouter");
        routerMethod.setAccessible(true);
        @SuppressWarnings("unchecked")
        RouterFunction<ServerResponse> router = (RouterFunction<ServerResponse>) routerMethod.invoke(config);

        ServerRequest matchReq = ServerRequest.create(
            MockServerWebExchange.from(MockServerHttpRequest.get("/bangumis/page/2")),
            HandlerStrategies.withDefaults().messageReaders()
        );
        var cleanHandler = router.route(matchReq).block();
        assertNotNull(cleanHandler);
        RenderingResponse cleanResp = (RenderingResponse) cleanHandler.handle(matchReq).block();
        assertNotNull(cleanResp);
        BangumiListResult cleanModel = (BangumiListResult) cleanResp.model().get("bangumis");
        assertEquals(20, cleanModel.getSize());
        assertTrue(cleanModel.isSizeFromConfig());
        assertEquals("/bangumis/page/1?typeNum=1&status=0", cleanModel.getPrevUrl());
        assertEquals("/bangumis/page/3?typeNum=1&status=0", cleanModel.getNextUrl());

        ServerRequest sizedMatchReq = ServerRequest.create(
            MockServerWebExchange.from(MockServerHttpRequest.get("/bangumis/page/2?size=7")),
            HandlerStrategies.withDefaults().messageReaders()
        );
        var sizedHandler = router.route(sizedMatchReq).block();
        assertNotNull(sizedHandler);
        RenderingResponse sizedResp = (RenderingResponse) sizedHandler.handle(sizedMatchReq).block();
        assertNotNull(sizedResp);
        BangumiListResult sizedModel = (BangumiListResult) sizedResp.model().get("bangumis");
        assertEquals(7, sizedModel.getSize());
        assertFalse(sizedModel.isSizeFromConfig());
        assertEquals("/bangumis/page/1?typeNum=1&status=0&size=7", sizedModel.getPrevUrl());
        assertEquals("/bangumis/page/3?typeNum=1&status=0&size=7", sizedModel.getNextUrl());
    }

    @Test
    void legacySyncMethodsValidateBoundsClampPageSizeAndPreventOffsetOverflow() {
        BangumiQueryService qs = mock(BangumiQueryService.class);
        when(qs.legacyGetBiliDataSync(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(List.of());
        BangumiFinder boundedFinder = new BangumiFinder(qs);

        // 非法 typeNum / status / ps / pn 返回空或 0 且不调用仓储
        assertTrue(boundedFinder.getBiliData(99, 0, 10, 1).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, -1, 10, 1).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, 99, 10, 1).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, 0, 0, 1).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, 0, -5, 1).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, 0, 10, 0).isEmpty());
        assertTrue(boundedFinder.getBiliData(1, 0, 10, Integer.MAX_VALUE).isEmpty(), "offset 溢出不得传入 SQLite");
        assertTrue(boundedFinder.getBiliDataAll(99, 0).isEmpty());
        assertTrue(boundedFinder.getBiliDataAll(1, -1).isEmpty());
        assertTrue(boundedFinder.getBiliDataAll(1, 99).isEmpty());
        assertEquals(0, boundedFinder.getDataTotal(99, 0));
        assertEquals(0, boundedFinder.getDataTotal(1, -1));
        assertEquals(0, boundedFinder.getDataTotal(1, 99));
        verifyNoInteractions(qs);

        // 超大 ps 收敛为 200
        boundedFinder.getBiliData(1, 0, 99999, 1);
        verify(qs).legacyGetBiliDataSync(1, 0, 0, 200);

        // 存储异常安全降级为 [] / 0
        BangumiStore brokenStore = mock(BangumiStore.class);
        when(brokenStore.list(anyInt(), anyInt(), anyInt(), anyInt()))
            .thenThrow(new top.roozen.bangumi.sqlite.StorageUnavailableException("down"));
        when(brokenStore.listAll(anyInt(), anyInt()))
            .thenThrow(new IllegalStateException("sql error"));
        when(brokenStore.count(anyInt(), anyInt()))
            .thenThrow(new IllegalStateException("sql error"));
        BangumiFinder degraded = new BangumiFinder(new BangumiQueryService(brokenStore));
        assertTrue(degraded.getBiliData(1, 0, 10, 1).isEmpty());
        assertTrue(degraded.getBiliDataAll(1, 0).isEmpty());
        assertEquals(0, degraded.getDataTotal(1, 0));
    }
}
