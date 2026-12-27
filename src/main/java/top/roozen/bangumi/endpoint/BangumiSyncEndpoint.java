package top.roozen.bangumi.endpoint;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import top.roozen.bangumi.service.BangumiSyncService;
import top.roozen.bangumi.sqlite.BangumiStore;

@Component
public class BangumiSyncEndpoint implements CustomEndpoint {

    private static final String TAG = "console.api.bangumi.roozen.top/v1alpha1/BangumiSync";
    private final BangumiSyncService syncService;
    private final BangumiStore store;

    public BangumiSyncEndpoint(BangumiSyncService syncService, BangumiStore store) {
        this.syncService = syncService;
        this.store = store;
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
            .POST("bangumis/sync", req -> syncService.syncAll()
                .flatMap(report -> ServerResponse.ok().bodyValue(report))
                .onErrorResume(e -> Mono.error(new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e))),
                builder -> builder.operationId("TriggerBangumiSync")
                    .description("立即从哔哩哔哩同步追番/追剧到本地缓存")
                    .tag(TAG))
            .GET("bangumis/sync-status", req -> statusMono()
                .flatMap(status -> ServerResponse.ok().bodyValue(status)),
                builder -> builder.operationId("GetBangumiSyncStatus")
                    .description("查询本地缓存数量与最近同步状态")
                    .tag(TAG))
            .build();
    }

    private Mono<Map<String, Object>> statusMono() {
        return Mono.fromCallable(() -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("engine", "sqlite-local-cache");
            m.put("storageAvailable", store.isAvailable());
            m.put("syncing", syncService.isSyncing());
            m.put("totalCached", store.countTotalAll());
            m.put("type1LastSyncAt", store.lastSyncAt(1));
            m.put("type2LastSyncAt", store.lastSyncAt(2));
            return m;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("console.api.bangumi.roozen.top/v1alpha1");
    }
}