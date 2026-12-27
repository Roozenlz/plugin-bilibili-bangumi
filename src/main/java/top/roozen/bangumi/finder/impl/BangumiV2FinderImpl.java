package top.roozen.bangumi.finder.impl;

import java.util.Map;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.theme.finders.Finder;
import top.roozen.bangumi.finder.BangumiV2Finder;
import top.roozen.bangumi.service.BangumiQueryService;
import top.roozen.bangumi.vo.BangumiItemVo;
import top.roozen.bangumi.vo.BangumiOverviewVo;
import top.roozen.bangumi.vo.BangumiPageVo;
import top.roozen.bangumi.vo.BangumiStatsVo;

@Finder("bangumiV2Finder")
public class BangumiV2FinderImpl implements BangumiV2Finder {

    private final BangumiQueryService queryService;

    public BangumiV2FinderImpl(BangumiQueryService queryService) {
        this.queryService = queryService;
    }

    @Override
    public Mono<BangumiPageVo> list(int typeNum, int status, int page, int size) {
        return queryService.page(normType(typeNum), normStatus(status), normPage(page), normSize(size));
    }

    @Override
    public Mono<BangumiPageVo> list(Map<String, Object> params) {
        Map<String, Object> safe = params == null ? Map.of() : params;
        int typeNum = BangumiQueryService.toInt(safe.get("typeNum"), 1);
        int status = BangumiQueryService.toInt(safe.get("status"), 0);
        int page = BangumiQueryService.toInt(safe.get("page"), 1);
        int size = BangumiQueryService.toInt(safe.get("size"), 12);
        return list(typeNum, status, page, size);
    }

    @Override
    public Flux<BangumiItemVo> listAll(int typeNum, int status) {
        return queryService.listAll(normType(typeNum), normStatus(status));
    }

    @Override
    public Mono<BangumiItemVo> get(int typeNum, String mediaId) {
        return queryService.get(normType(typeNum), mediaId);
    }

    @Override
    public Mono<BangumiOverviewVo> overview(int limit) {
        int safeLimit = limit < 1 ? 10 : Math.min(limit, 50);
        return queryService.overview(safeLimit);
    }

    @Override
    public Mono<BangumiStatsVo> stats() {
        return queryService.stats();
    }

    @Override
    public Mono<Boolean> hasData() {
        return queryService.hasData();
    }

    @Override
    public boolean isAvailable() {
        return queryService.isAvailable();
    }

    private static int normType(int t) { return t == 2 ? 2 : 1; }
    private static int normStatus(int s) { return s >= 0 && s <= 3 ? s : 0; }
    private static int normPage(int p) { return Math.max(1, p); }
    private static int normSize(int s) { return Math.max(1, Math.min(100, s)); }
}
