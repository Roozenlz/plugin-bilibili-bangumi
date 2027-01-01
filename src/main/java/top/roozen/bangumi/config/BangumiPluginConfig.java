package top.roozen.bangumi.config;

import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.function.server.ServerRequest;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;
import top.roozen.bangumi.finder.BangumiFinder;

@Configuration
@RequiredArgsConstructor
public class BangumiPluginConfig {
    private final BangumiFinder bangumiFinder;
    private final ReactiveSettingFetcher settingFetcher;

    @Bean
    RouterFunction<ServerResponse> repoTemplateRouter() {
        return RouterFunctions.route()
            .GET("/bangumis/page/{page:\\d+}", request -> {
                int page = NumberUtils.toInt(request.pathVariable("page"), 1);
                return handleBangumis(request, page);
            })
            .GET("/bangumis", request -> {
                int page = NumberUtils.toInt(request.queryParam("page").orElse(null), 1);
                return handleBangumis(request, page);
            })
            .build();
    }

    private Mono<ServerResponse> handleBangumis(ServerRequest request, int page) {
        int typeNum = NumberUtils.toInt(request.queryParam("typeNum").orElse(null), 1);
        int status = NumberUtils.toInt(request.queryParam("status").orElse(null), 0);
        return BangumiFinder.resolveDefaultPageSize(settingFetcher)
            .flatMap(defaultSize -> {
                var sizeParam = request.queryParam("size").map(String::trim).filter(s -> !s.isEmpty());
                boolean sizeFromConfig = sizeParam.isEmpty();
                int size = sizeParam.map(s -> NumberUtils.toInt(s, defaultSize)).orElse(defaultSize);
                return bangumiFinder.list(typeNum, status, page, size, sizeFromConfig);
            })
            .flatMap(bangumiList -> {
                Map<String, Object> model = new HashMap<>();
                model.put("bangumis", bangumiList);
                return ServerResponse.ok().render("bangumis", model);
            });
    }
}
