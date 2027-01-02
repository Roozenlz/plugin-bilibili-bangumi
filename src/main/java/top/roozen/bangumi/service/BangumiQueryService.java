package top.roozen.bangumi.service;

import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BangumiListResult;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.vo.BangumiItemVo;
import top.roozen.bangumi.vo.BangumiOverviewVo;
import top.roozen.bangumi.vo.BangumiPageVo;
import top.roozen.bangumi.vo.BangumiStatsVo;

/** 新旧 Finder 共用的本地查询层：响应式路径统一放到 boundedElastic 并记录降级日志，旧版同步方法直读本地仓储。 */
@Slf4j
@Service
public class BangumiQueryService {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(8);
    private final BangumiStore store;

    public BangumiQueryService(BangumiStore store) {
        this.store = store;
    }

    // ---- 响应式查询（供新版 Finder 直接使用，零 block） ----

    public Mono<BangumiPageVo> page(int typeNum, int status, int page, int size) {
        return Mono.fromCallable(() -> {
            int offset = (int) Math.min(Integer.MAX_VALUE, (long) (page - 1) * size);
            BangumiStore.PageSlice slice = store.pageSlice(typeNum, status, offset, size);
            List<BangumiItemVo> items = slice.items().stream().map(BangumiQueryService::toVo).toList();
            return BangumiPageVo.builder()
                .items(items).page(page).size(size).total(slice.total())
                .typeNum(typeNum).status(status).build();
        })
        .subscribeOn(Schedulers.boundedElastic())
        .timeout(READ_TIMEOUT)
        .doOnError(e -> log.warn("[Bangumi] 查询失败 op=page typeNum={} status={} page={} size={} err={}",
            typeNum, status, page, size, safeErr(e)))
        .onErrorResume(e -> Mono.just(BangumiPageVo.builder()
            .items(List.of()).page(page).size(size).total(0L).typeNum(typeNum).status(status).build()));
    }

    public Flux<BangumiItemVo> listAll(int typeNum, int status) {
        return Mono.fromCallable(() -> store.listAll(typeNum, status))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=listAll typeNum={} status={} err={}",
                typeNum, status, safeErr(e)))
            .onErrorReturn(List.of())
            .flatMapMany(Flux::fromIterable)
            .map(BangumiQueryService::toVo);
    }

    public Mono<BangumiItemVo> get(int typeNum, String mediaId) {
        if (mediaId == null || mediaId.isBlank()) return Mono.empty();
        String normalizedId = mediaId.trim();
        return Mono.fromCallable(() -> store.findById(typeNum, normalizedId))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .flatMap(Mono::justOrEmpty)
            .map(BangumiQueryService::toVo)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=get typeNum={} mediaId={} err={}",
                typeNum, normalizedId, safeErr(e)))
            .onErrorResume(e -> Mono.empty());
    }

    public Mono<BangumiOverviewVo> overview(int limit) {
        return Mono.fromCallable(() -> {
            BangumiStore.OverviewSlice s = store.overview(limit);
            boolean ready = (s.animeTotal() + s.tvTotal()) > 0;
            return BangumiOverviewVo.builder()
                .anime(s.anime().stream().map(BangumiQueryService::toVo).toList())
                .tv(s.tv().stream().map(BangumiQueryService::toVo).toList())
                .animeTotal(s.animeTotal())
                .tvTotal(s.tvTotal())
                .lastSyncAt(s.lastSyncAt())
                .ready(ready)
                .build();
        })
        .subscribeOn(Schedulers.boundedElastic())
        .timeout(READ_TIMEOUT)
        .doOnError(e -> log.warn("[Bangumi] 查询失败 op=overview limit={} err={}", limit, safeErr(e)))
        .onErrorResume(e -> Mono.just(BangumiOverviewVo.builder()
            .anime(List.of()).tv(List.of()).animeTotal(0L).tvTotal(0L).lastSyncAt(null).ready(false).build()));
    }

    public Mono<BangumiStatsVo> stats() {
        return Mono.fromCallable(this::buildStats)
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=stats err={}", safeErr(e)))
            .onErrorResume(e -> Mono.just(BangumiStatsVo.builder().build()));
    }

    public Mono<Boolean> hasData() {
        return Mono.fromCallable(() -> store.countTotalAll() > 0)
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=hasData err={}", safeErr(e)))
            .onErrorReturn(false);
    }

    public boolean isAvailable() {
        return store.isAvailable();
    }

    // ---- 旧版同步签名直读（避免嵌套 block + boundedElastic 超时竞争） ----

    /** 旧版 getBiliData 直读入口：offset/limit 由 BangumiFinder 保证非负且未溢出，不做额外 type/status 过滤。 */
    public List<Bangumi> legacyGetBiliDataSync(int typeNum, int status, int offset, int limit) {
        try {
            return store.list(typeNum, status, offset, limit);
        } catch (RuntimeException e) {
            log.warn("[Bangumi] 查询失败 op=legacyGetBiliData typeNum={} status={} offset={} limit={} err={}",
                typeNum, status, offset, limit, safeErr(e));
            return List.of();
        }
    }

    public List<Bangumi> legacyGetBiliDataAllSync(int typeNum, int status) {
        try {
            return store.listAll(typeNum, status);
        } catch (RuntimeException e) {
            log.warn("[Bangumi] 查询失败 op=legacyGetBiliDataAll typeNum={} status={} err={}",
                typeNum, status, safeErr(e));
            return List.of();
        }
    }

    public int legacyGetDataTotalSync(int typeNum, int status) {
        try {
            return (int) Math.min(Integer.MAX_VALUE, store.count(typeNum, status));
        } catch (RuntimeException e) {
            log.warn("[Bangumi] 查询失败 op=legacyGetDataTotal typeNum={} status={} err={}",
                typeNum, status, safeErr(e));
            return 0;
        }
    }

    // ---- 旧版响应式兼容适配器 ----

    public Mono<List<Bangumi>> legacyGetBiliData(int typeNum, int status, int ps, int pn) {
        if (ps < 1 || pn < 1) return Mono.just(List.of());
        long offsetLong = (long) (pn - 1) * ps;
        if (offsetLong >= Integer.MAX_VALUE) return Mono.just(List.of());
        int offset = (int) offsetLong;
        return Mono.fromCallable(() -> store.list(typeNum, status, offset, ps))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=legacyGetBiliData typeNum={} status={} ps={} pn={} err={}",
                typeNum, status, ps, pn, safeErr(e)))
            .onErrorReturn(List.of());
    }

    public Mono<List<Bangumi>> legacyGetBiliDataAll(int typeNum, int status) {
        return Mono.fromCallable(() -> store.listAll(typeNum, status))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=legacyGetBiliDataAll typeNum={} status={} err={}",
                typeNum, status, safeErr(e)))
            .onErrorReturn(List.of());
    }

    public Mono<Integer> legacyGetDataTotal(int typeNum, int status) {
        return Mono.fromCallable(() -> (int) Math.min(Integer.MAX_VALUE, store.count(typeNum, status)))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .doOnError(e -> log.warn("[Bangumi] 查询失败 op=legacyGetDataTotal typeNum={} status={} err={}",
                typeNum, status, safeErr(e)))
            .onErrorReturn(0);
    }

    public Mono<BangumiListResult> legacyList(int typeNum, int status, int page, int size, boolean sizeFromConfig) {
        return Mono.fromCallable(() -> {
            int offset = (int) Math.min(Integer.MAX_VALUE, (long) (page - 1) * size);
            BangumiStore.PageSlice slice = store.pageSlice(typeNum, status, offset, size);
            return new BangumiListResult(slice.items(), page, size, slice.total(), typeNum, status, sizeFromConfig);
        })
        .subscribeOn(Schedulers.boundedElastic())
        .timeout(READ_TIMEOUT)
        .doOnError(e -> log.warn("[Bangumi] 查询失败 op=legacyList typeNum={} status={} page={} size={} err={}",
            typeNum, status, page, size, safeErr(e)))
        .onErrorResume(e -> Mono.just(new BangumiListResult(List.of(), page, size, 0L, typeNum, status, sizeFromConfig)));
    }

    private static String safeErr(Throwable e) {
        if (e == null) return "unknown";
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + msg;
    }

    private BangumiStatsVo buildStats() {
        BangumiStore.StatusCounts c = store.statusCounts();
        return BangumiStatsVo.builder()
            .animeTotal(c.animeTotal()).tvTotal(c.tvTotal())
            .animeWish(c.get(1, 1)).animeWatching(c.get(1, 2)).animeWatched(c.get(1, 3))
            .tvWish(c.get(2, 1)).tvWatching(c.get(2, 2)).tvWatched(c.get(2, 3))
            .lastSyncAt(c.lastSyncAt())
            .build();
    }

    private static BangumiItemVo toVo(Bangumi b) {
        Bangumi.BangumiSpec s = b.getSpec();
        if (s == null) return BangumiItemVo.builder().build();
        return BangumiItemVo.builder()
            .id(s.getId()).title(s.getTitle()).type(s.getType()).area(s.getArea())
            .cover(s.getCover()).totalCount(s.getTotalCount()).follow(s.getFollow())
            .view(s.getView()).danmaku(s.getDanmaku()).coin(s.getCoin()).score(s.getScore())
            .des(s.getDes()).url(s.getUrl()).status(s.getStatus()).typeNum(s.getTypeNum())
            .myScore(s.getMyScore()).myRemark(s.getMyRemark())
            .build();
    }

    public static int toInt(Object value, int defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof Number n) return n.intValue();
        if (value instanceof String s) return NumberUtils.toInt(s.trim(), defaultValue);
        return defaultValue;
    }
}
