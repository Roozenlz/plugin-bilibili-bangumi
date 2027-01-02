package top.roozen.bangumi.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;
import top.roozen.bangumi.client.IBilibiliBangumiClient;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.sqlite.StorageUnavailableException;

class BangumiQueryServiceTest {

    private BangumiStore store;
    private BangumiQueryService queryService;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        store = mock(BangumiStore.class);
        queryService = new BangumiQueryService(store);
        logger = (Logger) LoggerFactory.getLogger(BangumiQueryService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void degradesGracefullyAndLogsWarnOnStorageErrors() {
        when(store.pageSlice(anyInt(), anyInt(), anyInt(), anyInt()))
            .thenThrow(new StorageUnavailableException("db offline"));
        when(store.listAll(anyInt(), anyInt()))
            .thenThrow(new IllegalStateException("sql boom"));
        when(store.findById(anyInt(), anyString()))
            .thenThrow(new StorageUnavailableException("db offline"));
        when(store.overview(anyInt()))
            .thenThrow(new IllegalStateException("sql boom"));
        when(store.statusCounts())
            .thenThrow(new StorageUnavailableException("db offline"));
        when(store.countTotalAll())
            .thenThrow(new IllegalStateException("sql boom"));
        when(store.list(anyInt(), anyInt(), anyInt(), anyInt()))
            .thenThrow(new StorageUnavailableException("db offline"));
        when(store.count(anyInt(), anyInt()))
            .thenThrow(new IllegalStateException("sql boom"));

        assertTrue(queryService.page(1, 0, 1, 10).block().getItems().isEmpty());
        assertTrue(queryService.listAll(1, 0).collectList().block().isEmpty());
        assertNull(queryService.get(1, "42").block());
        assertFalse(queryService.overview(5).block().isReady());
        assertEquals(0L, queryService.stats().block().getAnimeTotal());
        assertFalse(queryService.hasData().block());
        assertTrue(queryService.legacyList(1, 0, 1, 10, true).block().getItems().isEmpty());
        assertTrue(queryService.legacyGetBiliDataSync(1, 0, 0, 10).isEmpty());
        assertTrue(queryService.legacyGetBiliDataAllSync(1, 0).isEmpty());
        assertEquals(0, queryService.legacyGetDataTotalSync(1, 0));

        List<ILoggingEvent> warns = appender.list.stream()
            .filter(e -> e.getLevel() == Level.WARN)
            .toList();
        assertTrue(warns.size() >= 10, "每个降级分支都必须记录 WARN 日志，实际=" + warns.size());
        assertTrue(warns.stream().anyMatch(e -> e.getFormattedMessage().contains("op=page")));
        assertTrue(warns.stream().anyMatch(e -> e.getFormattedMessage().contains("op=overview")));
        assertTrue(warns.stream().anyMatch(e -> e.getFormattedMessage().contains("op=legacyGetDataTotal")));
        assertTrue(warns.stream().anyMatch(e -> e.getFormattedMessage().contains("op=legacyList")
            && e.getFormattedMessage().contains("StorageUnavailableException")),
            "legacyList 遇到 StorageUnavailableException 必须记录 WARN 并降级为空结果而非抛 503");
        var legacyRes = queryService.legacyList(1, 0, 1, 10, true).block();
        assertNotNull(legacyRes);
        assertEquals(0L, legacyRes.getTotal());
        assertTrue(legacyRes.getItems().isEmpty());
    }

    @Test
    void shutdownRejectsNewSyncAndSchedulerRuns() {
        IBilibiliBangumiClient client = mock(IBilibiliBangumiClient.class);
        ReactiveSettingFetcher settings = mock(ReactiveSettingFetcher.class);
        when(settings.fetch(eq("base"), eq(Map.class)))
            .thenReturn(Mono.just(Map.of("vmid", "12345", "sync_interval_value", 30)));
        BangumiSyncService syncService = new BangumiSyncService(client, settings, store);
        BangumiSyncScheduler scheduler = new BangumiSyncScheduler(syncService, store, new AtomicLong(1_000_000L)::get, false);

        scheduler.destroy();
        syncService.destroy();

        scheduler.runIfDue().block();
        BangumiSyncService.SyncReport report = syncService.syncAll().block();
        assertNotNull(report);
        assertFalse(report.triggered());
        assertTrue(report.message().contains("关闭"));
        verifyNoInteractions(client);
    }
}
