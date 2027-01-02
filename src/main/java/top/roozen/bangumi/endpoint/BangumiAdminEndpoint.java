package top.roozen.bangumi.endpoint;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import top.roozen.bangumi.service.BangumiSyncScheduler;
import top.roozen.bangumi.service.BangumiSyncService;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.sqlite.StorageUnavailableException;
import top.roozen.bangumi.vo.BangumiAdminItemVo;

@Slf4j
@Component
public class BangumiAdminEndpoint implements CustomEndpoint {

    private static final String TAG = "console.api.bangumi.roozen.top/v1alpha1/BangumiAdmin";
    private final BangumiStore store;
    private final BangumiSyncService syncService;
    private final BangumiSyncScheduler syncScheduler;

    public BangumiAdminEndpoint(BangumiStore store, BangumiSyncService syncService, BangumiSyncScheduler syncScheduler) {
        this.store = store;
        this.syncService = syncService;
        this.syncScheduler = syncScheduler;
    }

    @Data
    public static class BangumiMarkPayload {
        private Integer typeNum;
        private String mediaId;
        private String myScore;
        private String myRemark;
        private Boolean hidden;
    }

    public record AdminListResponse(List<BangumiAdminItemVo> items, int page, int size, long total, int totalPages) {}

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
            .GET("bangumis", this::listAdminBangumis,
                builder -> builder.operationId("ListBangumiAdminItems").description("查询本地缓存条目（含用户标记）").tag(TAG))
            .GET("bangumis/admin-stats", this::adminStats,
                builder -> builder.operationId("GetBangumiAdminStats").description("获取后台统计概览").tag(TAG))
            .PUT("bangumis/mark", this::saveMark,
                builder -> builder.operationId("SaveBangumiUserMark").description("保存个人评分、短评与隐藏设置").tag(TAG))
            .build();
    }

    private Mono<ServerResponse> listAdminBangumis(ServerRequest req) {
        int typeNum = intParam(req, "typeNum", 0);
        int status = intParam(req, "status", 0);
        String visibility = req.queryParam("visibility").orElse("all");
        String sort = req.queryParam("sort").orElse("default");
        String keyword = req.queryParam("keyword").orElse("");
        int page = Math.max(1, intParam(req, "page", 1));
        int size = Math.max(1, Math.min(96, intParam(req, "size", 24)));
        final int safeTypeNum = (typeNum == 1 || typeNum == 2) ? typeNum : 0;
        final int safeStatus = (status >= 0 && status <= 3) ? status : 0;
        final String safeVisibility = switch (visibility) { case "visible", "hidden" -> visibility; default -> "all"; };
        final String safeSort = switch (sort) { case "score", "title", "updated" -> sort; default -> "default"; };
        return Mono.fromCallable(() -> {
            long offset = (long) (page - 1) * size;
            BangumiStore.AdminPage p;
            if (offset > Integer.MAX_VALUE) {
                // 超出 int OFFSET 可表达范围时仅查询真实 total（limit=0 不返回首页数据）
                BangumiStore.AdminPage meta = store.listAdmin(
                    safeTypeNum, safeStatus, safeVisibility, safeSort, keyword, 0, 0);
                p = new BangumiStore.AdminPage(List.of(), meta.total());
            } else {
                p = store.listAdmin(safeTypeNum, safeStatus, safeVisibility, safeSort, keyword, (int) offset, size);
            }
            int totalPages = size > 0 ? (int) Math.ceil((double) p.total() / size) : 0;
            return new AdminListResponse(p.items(), page, size, p.total(), totalPages);
        }).subscribeOn(Schedulers.boundedElastic())
            .flatMap(body -> ServerResponse.ok().bodyValue(body))
            .onErrorResume(StorageUnavailableException.class, e -> {
                log.warn("[Bangumi] 查询管理列表失败：本地存储不可用", e);
                return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "本地缓存存储暂不可用，请稍后重试"));
            })
            .onErrorResume(IllegalStateException.class, e -> {
                log.error("[Bangumi] 查询管理列表失败", e);
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "查询列表失败，请稍后重试"));
            });
    }

    private Mono<ServerResponse> adminStats(ServerRequest req) {
        return syncService.loadSettings().flatMap(settings ->
            Mono.fromCallable(() -> {
                BangumiStore.AdminStats s = store.adminStats();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("total", s.total());
                m.put("visibleTotal", s.visibleTotal());
                m.put("hiddenTotal", s.hiddenTotal());
                m.put("watchingTotal", s.watchingTotal());
                m.put("animeTotal", s.animeVisible());
                m.put("tvTotal", s.tvVisible());
                m.put("lastSyncAt", s.lastSyncAt());
                m.put("syncing", syncService.isSyncing());
                m.put("storageAvailable", store.isAvailable());
                m.put("syncIntervalMinutes", settings.syncIntervalMinutes());
                m.put("syncEnabled", settings.syncIntervalMinutes() > 0);
                m.put("nextSyncAt", settings.syncIntervalMinutes() > 0 ? syncScheduler.nextDueAtMillis() : null);
                return m;
            }).subscribeOn(Schedulers.boundedElastic())
        ).flatMap(body -> ServerResponse.ok().bodyValue(body))
            .onErrorResume(StorageUnavailableException.class, e -> {
                log.warn("[Bangumi] 查询后台统计失败：本地存储不可用", e);
                return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "本地缓存存储暂不可用，请稍后重试"));
            })
            .onErrorResume(IllegalStateException.class, e -> {
                log.error("[Bangumi] 查询后台统计失败", e);
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "查询统计失败，请稍后重试"));
            });
    }

    private Mono<ServerResponse> saveMark(ServerRequest req) {
        return req.bodyToMono(BangumiMarkPayload.class)
            .flatMap(p -> {
                int typeNum = p.getTypeNum() != null ? p.getTypeNum() : 0;
                String mediaId = p.getMediaId() != null ? p.getMediaId().trim() : "";
                if ((typeNum != 1 && typeNum != 2) || mediaId.isEmpty() || mediaId.length() > 64) {
                    return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "typeNum 或 mediaId 参数不合法"));
                }
                return Mono.fromCallable(() -> store.saveMark(typeNum, mediaId, p.getMyScore(), p.getMyRemark(), Boolean.TRUE.equals(p.getHidden())))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(item -> ServerResponse.ok().bodyValue(item))
                    .onErrorResume(IllegalArgumentException.class, e -> Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage())))
                    .onErrorResume(NoSuchElementException.class, e -> Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage())))
                    .onErrorResume(StorageUnavailableException.class, e -> {
                        log.warn("[Bangumi] 保存标记失败：本地存储不可用", e);
                        return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "本地缓存存储暂不可用，请稍后重试"));
                    })
                    .onErrorResume(IllegalStateException.class, e -> {
                        log.error("[Bangumi] 保存标记失败：数据库/事务异常 typeNum={} mediaId={}", typeNum, mediaId, e);
                        return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "保存标记失败，请稍后重试"));
                    });
            })
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空")));
    }

    private static int intParam(ServerRequest req, String name, int def) {
        String raw = req.queryParam(name).orElse(null);
        if (raw == null) return def;
        try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException e) { return def; }
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("console.api.bangumi.roozen.top/v1alpha1");
    }
}
