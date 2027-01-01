package top.roozen.bangumi.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import top.roozen.bangumi.client.BilibiliApiException;
import top.roozen.bangumi.sqlite.BangumiStore;

class BangumiSyncSchedulerTest {

    private AtomicLong clock;
    private BangumiSyncService syncService;
    private BangumiStore store;
    private BangumiSyncScheduler scheduler;

    @BeforeEach
    void setUp() {
        clock = new AtomicLong(1_700_000_000_000L);
        syncService = mock(BangumiSyncService.class);
        store = mock(BangumiStore.class);
        when(syncService.isSyncing()).thenReturn(false);
        when(store.lastSyncAt(anyInt())).thenReturn(null);
        scheduler = new BangumiSyncScheduler(syncService, store, clock::get, false);
    }

    @Test
    void skipsAutoSyncWhenVmidIsMissingOrInvalid() {
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("", true, 10, 30)));
        scheduler.runIfDue().block();
        verify(syncService, never()).syncAll();
        assertNull(scheduler.nextDueAtMillis());

        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("not-digits", true, 10, 30)));
        scheduler.runIfDue().block();
        verify(syncService, never()).syncAll();
        assertNull(scheduler.nextDueAtMillis());
    }

    @Test
    void rateLimitCooldownSurvivesIntervalChangesAndDisableToggle() {
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("12345", true, 10, 30)));
        BangumiSyncService.SyncReport rateLimitedReport = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, false, -1, "限流",
                BilibiliApiException.ErrorKind.RATE_LIMITED.name())),
            50L,
            "触发风控限流"
        );
        when(syncService.syncAll()).thenReturn(Mono.just(rateLimitedReport));

        scheduler.runIfDue().block();
        verify(syncService, times(1)).syncAll();
        long expectedCooldownUntil = clock.get() + BangumiSyncScheduler.RATE_LIMIT_COOLDOWN_MS;
        assertEquals(expectedCooldownUntil, scheduler.cooldownUntilMillis());
        assertEquals(expectedCooldownUntil, scheduler.nextDueAtMillis());

        // 10 分钟后修改同步间隔为 10 分钟，不得重置或缩短风控冷却期
        clock.addAndGet(10 * 60_000L);
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("12345", true, 20, 10)));
        scheduler.runIfDue().block();
        verify(syncService, times(1)).syncAll();
        assertEquals(expectedCooldownUntil, scheduler.cooldownUntilMillis());

        // 暂时关闭自动同步再重新开启，仍不得清除冷却期
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("12345", true, 20, 0)));
        scheduler.runIfDue().block();
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("12345", true, 20, 5)));
        scheduler.runIfDue().block();
        verify(syncService, times(1)).syncAll();
        assertEquals(expectedCooldownUntil, scheduler.cooldownUntilMillis());

        // 冷却期到期后恢复同步
        clock.set(expectedCooldownUntil + 1000L);
        BangumiSyncService.SyncReport okReport = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, true, 10, "ok")),
            20L,
            "完成"
        );
        when(syncService.syncAll()).thenReturn(Mono.just(okReport));
        scheduler.runIfDue().block();
        verify(syncService, times(2)).syncAll();
        assertNull(scheduler.cooldownUntilMillis());
    }

    @Test
    void permanentConfigErrorBacksOffUntilCooldownOrVmidChange() {
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("11111", true, 10, 10)));
        BangumiSyncService.SyncReport privacyReport = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, false, -1, "53013 隐私未公开",
                BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name())),
            10L,
            "53013 隐私未公开"
        );
        when(syncService.syncAll()).thenReturn(Mono.just(privacyReport));

        scheduler.runIfDue().block();
        verify(syncService, times(1)).syncAll();

        // 同 UID 且仅过 15 分钟（即使修改间隔为 5 分钟）也不重试
        clock.addAndGet(15 * 60_000L);
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("11111", true, 10, 5)));
        scheduler.runIfDue().block();
        verify(syncService, times(1)).syncAll();

        // 用户修改了 UID 后允许立即重试
        BangumiSyncService.SyncReport okReport = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, true, 3, "ok")),
            15L,
            "完成"
        );
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("22222", true, 10, 5)));
        when(syncService.syncAll()).thenReturn(Mono.just(okReport));
        scheduler.runIfDue().block();
        verify(syncService, times(2)).syncAll();
        assertNull(scheduler.cooldownUntilMillis());
    }

    @Test
    void transientErrorRetriesAfterShortDelayCappedByInterval() {
        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("12345", true, 10, 30)));
        BangumiSyncService.SyncReport transientReport = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, false, -1, "网络超时",
                BilibiliApiException.ErrorKind.TRANSIENT.name())),
            10L,
            "网络超时"
        );
        when(syncService.syncAll()).thenReturn(Mono.just(transientReport));

        scheduler.runIfDue().block();
        assertEquals(clock.get() + BangumiSyncScheduler.TRANSIENT_RETRY_DELAY_MS, scheduler.nextDueAtMillis());
        assertNull(scheduler.cooldownUntilMillis());
    }
}
