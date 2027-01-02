package top.roozen.bangumi.service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import top.roozen.bangumi.client.BilibiliApiException;
import top.roozen.bangumi.client.BilibiliBangumiClient;
import top.roozen.bangumi.sqlite.BangumiStore;

@Slf4j
@Component
public class BangumiSyncScheduler implements DisposableBean {

    static final long RATE_LIMIT_COOLDOWN_MS = 60 * 60_000L;
    static final long PERMANENT_ERROR_COOLDOWN_MS = 60 * 60_000L;
    static final long TRANSIENT_RETRY_DELAY_MS = 10 * 60_000L;
    private static final long COLLISION_RETRY_DELAY_MS = 20_000L;

    private record ScheduleState(
        long lastKnownIntervalMinutes,
        String lastAttemptedVmid,
        long nextDueAt,
        long cooldownUntil,
        String lastErrorKind
    ) {
        static final ScheduleState INITIAL = new ScheduleState(Long.MIN_VALUE, "", 0L, 0L, null);
    }

    private final BangumiSyncService syncService;
    private final BangumiStore store;
    private final LongSupplier clock;
    private final Scheduler scheduler;
    private final Disposable subscription;
    private final AtomicReference<ScheduleState> stateRef = new AtomicReference<>(ScheduleState.INITIAL);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public BangumiSyncScheduler(BangumiSyncService syncService, BangumiStore store) {
        this(syncService, store, System::currentTimeMillis, true);
    }

    BangumiSyncScheduler(BangumiSyncService syncService, BangumiStore store, LongSupplier clock, boolean autoStart) {
        this.syncService = syncService;
        this.store = store;
        this.clock = clock;
        if (autoStart) {
            this.scheduler = Schedulers.newSingle("bangumi-cache-sync", true);
            // 启动后 12 秒首次检查（让插件完成启动），此后每 20 秒检查一次是否到期或周期有变化
            this.subscription = reactor.core.publisher.Flux.interval(Duration.ofSeconds(12), Duration.ofSeconds(20), scheduler)
                .flatMap(t -> runIfDue().onErrorResume(e -> {
                    log.warn("[Bangumi] 定时同步检查异常: {}", e.toString());
                    return Mono.empty();
                }))
                .subscribe(v -> {}, e -> log.error("[Bangumi] 定时同步循环终止", e));
        } else {
            this.scheduler = null;
            this.subscription = null;
        }
    }

    /** 下次自动同步预计时间戳（毫秒）；未开启自动同步或尚未排期时返回 null。 */
    public Long nextDueAtMillis() {
        long v = stateRef.get().nextDueAt();
        return v > 0 ? v : null;
    }

    /** 当前冷却截止时间戳（毫秒）；未处于冷却期时返回 null。 */
    Long cooldownUntilMillis() {
        long v = stateRef.get().cooldownUntil();
        return v > 0 ? v : null;
    }

    Mono<Void> runIfDue() {
        if (closed.get() || syncService.isClosed() || syncService.isSyncing()) return Mono.empty();
        return syncService.loadSettings().flatMap(settings -> {
            int intervalMinutes = settings.syncIntervalMinutes();
            long intervalMs = intervalMinutes * 60_000L;
            String vmid = settings.vmid() == null ? "" : settings.vmid().trim();
            long now = clock.getAsLong();

            if (intervalMinutes <= 0) {
                stateRef.updateAndGet(s -> new ScheduleState(
                    intervalMinutes, s.lastAttemptedVmid(), 0L, s.cooldownUntil(), s.lastErrorKind()));
                return Mono.empty();
            }

            if (!BilibiliBangumiClient.isValidVmid(vmid)) {
                ScheduleState prev = stateRef.getAndUpdate(s -> new ScheduleState(
                    intervalMinutes, vmid, 0L, s.cooldownUntil(), s.lastErrorKind()));
                if (BilibiliBangumiClient.isValidVmid(prev.lastAttemptedVmid()) || prev.lastKnownIntervalMinutes() == Long.MIN_VALUE) {
                    log.warn("[Bangumi] 未配置有效的纯数字 B站 UID，已跳过自动同步");
                }
                return Mono.empty();
            }

            ScheduleState evaluated = stateRef.updateAndGet(s -> {
                boolean cooldownActive = now < s.cooldownUntil();
                if (cooldownActive && BilibiliApiException.ErrorKind.RATE_LIMITED.name().equals(s.lastErrorKind())) {
                    // 普通配置变更不得重置或缩短仍在生效中的风控冷却期
                    return new ScheduleState(intervalMinutes, s.lastAttemptedVmid(),
                        Math.max(s.nextDueAt(), s.cooldownUntil()), s.cooldownUntil(), s.lastErrorKind());
                }
                if (cooldownActive && BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name().equals(s.lastErrorKind())) {
                    if (vmid.equals(s.lastAttemptedVmid())) {
                        return new ScheduleState(intervalMinutes, s.lastAttemptedVmid(),
                            Math.max(s.nextDueAt(), s.cooldownUntil()), s.cooldownUntil(), s.lastErrorKind());
                    }
                    // 用户更改了 UID，允许立即重试
                    return new ScheduleState(intervalMinutes, vmid, now, 0L, null);
                }
                long nextDue = s.nextDueAt();
                if (s.lastKnownIntervalMinutes() != intervalMinutes) {
                    nextDue = now;
                }
                return new ScheduleState(intervalMinutes, s.lastAttemptedVmid(), nextDue, s.cooldownUntil(), s.lastErrorKind());
            });

            if (now < evaluated.nextDueAt()) return Mono.empty();

            return Mono.fromCallable(() -> {
                Long t1 = safeLastSync(1);
                Long t2 = safeLastSync(2);
                return Math.max(t1 != null ? t1 : 0L, t2 != null ? t2 : 0L);
            }).subscribeOn(Schedulers.boundedElastic()).flatMap(newest -> {
                if (newest > 0 && now - newest < intervalMs) {
                    long targetDue = Math.max(newest + intervalMs, evaluated.cooldownUntil());
                    stateRef.updateAndGet(s -> new ScheduleState(
                        s.lastKnownIntervalMinutes(), s.lastAttemptedVmid(), targetDue, s.cooldownUntil(), s.lastErrorKind()));
                    return Mono.empty();
                }
                if (closed.get() || syncService.isClosed()) {
                    return Mono.empty();
                }
                log.info("[Bangumi] 开始后台同步追番/追剧本地缓存...");
                return syncService.syncAll().doOnNext(rep -> applyReportSchedule(rep, vmid, intervalMs)).thenReturn("");
            }).then();
        });
    }

    private void applyReportSchedule(BangumiSyncService.SyncReport rep, String vmid, long intervalMs) {
        long finishedAt = clock.getAsLong();
        if (!rep.triggered()) {
            stateRef.updateAndGet(s -> {
                long nextDue = Math.max(finishedAt + COLLISION_RETRY_DELAY_MS, s.cooldownUntil());
                return new ScheduleState(s.lastKnownIntervalMinutes(), s.lastAttemptedVmid(), nextDue, s.cooldownUntil(), s.lastErrorKind());
            });
            return;
        }
        if (rep.allSuccess()) {
            stateRef.updateAndGet(s -> new ScheduleState(
                s.lastKnownIntervalMinutes(), vmid, finishedAt + intervalMs, 0L, null));
            return;
        }

        boolean rateLimited = rep.outcomes().stream()
            .anyMatch(o -> !o.success() && BilibiliApiException.ErrorKind.RATE_LIMITED.name().equals(o.errorKind()));
        boolean permanentConfig = rep.outcomes().stream()
            .anyMatch(o -> !o.success() && BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name().equals(o.errorKind()));

        if (rateLimited) {
            long cooldownMs = Math.max(intervalMs, RATE_LIMIT_COOLDOWN_MS);
            long until = finishedAt + cooldownMs;
            stateRef.updateAndGet(s -> {
                long effectiveUntil = Math.max(s.cooldownUntil(), until);
                return new ScheduleState(s.lastKnownIntervalMinutes(), vmid, effectiveUntil, effectiveUntil,
                    BilibiliApiException.ErrorKind.RATE_LIMITED.name());
            });
            log.warn("[Bangumi] 检测到 B站风控限流，自动同步进入冷却期（{} 分钟）", cooldownMs / 60_000L);
        } else if (permanentConfig) {
            long cooldownMs = Math.max(intervalMs, PERMANENT_ERROR_COOLDOWN_MS);
            long until = finishedAt + cooldownMs;
            stateRef.updateAndGet(s -> {
                long effectiveUntil = Math.max(s.cooldownUntil(), until);
                return new ScheduleState(s.lastKnownIntervalMinutes(), vmid, effectiveUntil, effectiveUntil,
                    BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name());
            });
            log.warn("[Bangumi] 检测到配置/权限错误，自动同步退避 {} 分钟（或修改 UID 后立即重试）", cooldownMs / 60_000L);
        } else {
            long delayMs = Math.min(intervalMs, TRANSIENT_RETRY_DELAY_MS);
            stateRef.updateAndGet(s -> new ScheduleState(
                s.lastKnownIntervalMinutes(), vmid, finishedAt + delayMs, 0L,
                BilibiliApiException.ErrorKind.TRANSIENT.name()));
        }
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
        if (closed.compareAndSet(false, true)) {
            log.info("[Bangumi] 定时同步调度器正在关闭，停止后续任务派发");
        }
        if (subscription != null) {
            subscription.dispose();
        }
        if (scheduler != null) {
            scheduler.dispose();
        }
    }
}