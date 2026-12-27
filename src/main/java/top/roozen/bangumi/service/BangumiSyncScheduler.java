package top.roozen.bangumi.service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import top.roozen.bangumi.sqlite.BangumiStore;

@Slf4j
@Component
public class BangumiSyncScheduler implements DisposableBean {

    private final BangumiSyncService syncService;
    private final BangumiStore store;
    private final Scheduler scheduler;
    private final Disposable subscription;
    private final AtomicLong nextDueAt = new AtomicLong(0L);
    private volatile long lastKnownIntervalMinutes = Long.MIN_VALUE;

    public BangumiSyncScheduler(BangumiSyncService syncService, BangumiStore store) {
        this.syncService = syncService;
        this.store = store;
        this.scheduler = Schedulers.newSingle("bangumi-cache-sync", true);
        // 启动后 12 秒首次检查（让插件完成启动），此后每 20 秒检查一次是否到期或周期有变化
        this.subscription = reactor.core.publisher.Flux.interval(Duration.ofSeconds(12), Duration.ofSeconds(20), scheduler)
            .flatMap(t -> runIfDue().onErrorResume(e -> {
                log.warn("[Bangumi] 定时同步检查异常: {}", e.toString());
                return Mono.empty();
            }))
            .subscribe(v -> {}, e -> log.error("[Bangumi] 定时同步循环终止", e));
    }

    /** 立即按新周期重排下一次自动同步时间；minutes <= 0 表示关闭自动同步。 */
    public void resetSchedule(int intervalMinutes) {
        lastKnownIntervalMinutes = intervalMinutes;
        if (intervalMinutes <= 0) {
            nextDueAt.set(0L);
        } else {
            nextDueAt.set(System.currentTimeMillis() + intervalMinutes * 60_000L);
        }
    }

    /** 下次自动同步预计时间戳（毫秒）；未开启自动同步或尚未排期时返回 null。 */
    public Long nextDueAtMillis() {
        long v = nextDueAt.get();
        return v > 0 ? v : null;
    }

    private Mono<Void> runIfDue() {
        if (syncService.isSyncing()) return Mono.empty();
        return syncService.loadSettings().flatMap(settings -> {
            int intervalMinutes = settings.syncIntervalMinutes();
            long intervalMs = intervalMinutes * 60_000L;
            if (intervalMinutes <= 0) {
                lastKnownIntervalMinutes = intervalMinutes;
                nextDueAt.set(0L);
                return Mono.empty();
            }
            if (lastKnownIntervalMinutes != intervalMinutes) {
                // 首次检查或在 Halo 插件设置页直接修改了间隔，按新周期重排（仍尊重最近一次同步时间）
                lastKnownIntervalMinutes = intervalMinutes;
                nextDueAt.set(System.currentTimeMillis());
            }
            long now = System.currentTimeMillis();
            if (now < nextDueAt.get()) return Mono.empty();
            return Mono.fromCallable(() -> {
                Long t1 = safeLastSync(1);
                Long t2 = safeLastSync(2);
                long newest = Math.max(t1 != null ? t1 : 0L, t2 != null ? t2 : 0L);
                return newest;
            }).subscribeOn(Schedulers.boundedElastic()).flatMap(newest -> {
                if (newest > 0 && now - newest < intervalMs) {
                    nextDueAt.set(newest + intervalMs);
                    return Mono.empty();
                }
                log.info("[Bangumi] 开始后台同步追番/追剧本地缓存...");
                return syncService.syncAll().doOnNext(rep -> {
                    long delay = rep.allSuccess() ? intervalMs : Math.min(intervalMs, 10 * 60_000L);
                    nextDueAt.set(System.currentTimeMillis() + delay);
                }).thenReturn("");
            }).then();
        });
    }

    private Long safeLastSync(int typeNum) {
        try {
            return store.lastSyncAt(typeNum);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public void destroy() {
        subscription.dispose();
        scheduler.dispose();
    }
}