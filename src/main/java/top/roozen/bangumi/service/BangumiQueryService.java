package top.roozen.bangumi.service;

import java.time.Duration;
import java.util.List;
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

/** 新旧 Finder 共用的本地查询层：所有 JDBC 操作统一放到 boundedElastic，并带超时与兜底。 */
@Service
public class BangumiQueryService {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);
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
        .onErrorResume(e -> Mono.just(BangumiPageVo.builder()
            .items(List.of()).page(page).size(size).total(0L).typeNum(typeNum).status(status).build()));
    }

    public Flux<BangumiItemVo> listAll(int typeNum, int status) {
        return Mono.fromCallable(() -> store.listAll(typeNum, status))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .onErrorReturn(List.of())
            .flatMapMany(Flux::fromIterable)
            .map(BangumiQueryService::toVo);
    }

    public Mono<BangumiItemVo> get(int typeNum, String mediaId) {
        if (mediaId == null || mediaId.isBlank()) return Mono.empty();
        return Mono.fromCallable(() -> store.findById(typeNum, mediaId.trim()))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .flatMap(Mono::justOrEmpty)
            .map(BangumiQueryService::toVo)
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
        .onErrorResume(e -> Mono.just(BangumiOverviewVo.builder()
            .anime(List.of()).tv(List.of()).animeTotal(0L).tvTotal(0L).lastSyncAt(null).ready(false).build()));
    }

    public Mono<BangumiStatsVo> stats() {
        return Mono.fromCallable(this::buildStats)
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .onErrorResume(e -> Mono.just(BangumiStatsVo.builder().build()));
    }

    public Mono<Boolean> hasData() {
        return Mono.fromCallable(() -> store.countTotalAll() > 0)
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(READ_TIMEOUT)
            .onErrorReturn(false);
    }

    public boolean isAvailable() {
        return store.isAvailable();
    }

    // ---- 旧版同步签名适配（仅由旧 bangumiFinder 调用） ----

    public Mono<List<Bangumi>> legacyGetBiliData(int typeNum, int status, int ps, int pn) {
        if (ps < 1 || pn < 1) return Mono.just(List.of());
        long offsetLong = (long) (pn - 1) * ps;
        int offset = offsetLong > Integer.MAX_VALUE - ps ? Integer.MAX_VALUE - ps : (int) offsetLong;
        return Mono.fromCallable(() -> store.list(typeNum, status, offset, ps))
            .subscribeOn(Schedulers.boundedElastic()).timeout(READ_TIMEOUT).onErrorReturn(List.of());
    }

    public Mono<List<Bangumi>> legacyGetBiliDataAll(int typeNum, int status) {
        return Mono.fromCallable(() -> store.listAll(typeNum, status))
            .subscribeOn(Schedulers.boundedElastic()).timeout(READ_TIMEOUT).onErrorReturn(List.of());
    }

    public Mono<Integer> legacyGetDataTotal(int typeNum, int status) {
        return Mono.fromCallable(() -> (int) Math.min(Integer.MAX_VALUE, store.count(typeNum, status)))
            .subscribeOn(Schedulers.boundedElastic()).timeout(READ_TIMEOUT).onErrorReturn(0);
    }

    public Mono<BangumiListResult> legacyList(int typeNum, int status, int page, int size, boolean sizeFromConfig) {
        return Mono.fromCallable(() -> {
            int offset = (int) Math.min(Integer.MAX_VALUE, (long) (page - 1) * size);
            BangumiStore.PageSlice slice = store.pageSlice(typeNum, status, offset, size);
            return new BangumiListResult(slice.items(), page, size, slice.total(), typeNum, status, sizeFromConfig);
        })
        .subscribeOn(Schedulers.boundedElastic()).timeout(READ_TIMEOUT)
        .onErrorResume(e -> Mono.just(new BangumiListResult(List.of(), page, size, 0L, typeNum, status, sizeFromConfig)));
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
