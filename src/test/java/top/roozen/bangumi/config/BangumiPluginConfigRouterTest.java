package top.roozen.bangumi.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.server.HandlerStrategies;
import org.springframework.web.reactive.function.server.RenderingResponse;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;
import run.halo.app.theme.TemplateNameResolver;
import run.halo.app.theme.router.ModelConst;
import top.roozen.bangumi.finder.BangumiFinder;
import top.roozen.bangumi.model.BangumiListResult;

class BangumiPluginConfigRouterTest {

    private BangumiFinder finder;
    private ReactiveSettingFetcher settingFetcher;
    private TemplateNameResolver templateNameResolver;
    private RouterFunction<ServerResponse> router;

    @BeforeEach
    void setUp() {
        finder = mock(BangumiFinder.class);
        settingFetcher = mock(ReactiveSettingFetcher.class);
        templateNameResolver = mock(TemplateNameResolver.class);
        when(settingFetcher.fetch(eq("base"), eq(Map.class)))
            .thenReturn(Mono.just(Map.of("pageSize", 20)));
        BangumiPluginConfig config = new BangumiPluginConfig(finder, settingFetcher, templateNameResolver);
        router = config.repoTemplateRouter();
    }

    @Test
    void prefersThemeTemplateWhenAvailableAndSetsTemplateId() {
        when(templateNameResolver.resolveTemplateNameOrDefault(any(), eq("bangumis")))
            .thenReturn(Mono.just("bangumis"));
        when(finder.list(1, 0, 1, 20, true))
            .thenReturn(Mono.just(new BangumiListResult(List.of(), 1, 20, 45, 1, 0, true)));

        ServerRequest req = ServerRequest.create(
            MockServerWebExchange.from(MockServerHttpRequest.get("/bangumis")),
            HandlerStrategies.withDefaults().messageReaders()
        );
        var handler = router.route(req).block();
        assertNotNull(handler);
        RenderingResponse resp = (RenderingResponse) handler.handle(req).block();
        assertNotNull(resp);
        assertEquals(200, resp.statusCode().value());
        assertEquals("bangumis", resp.name());
        assertEquals("bangumis", resp.model().get(ModelConst.TEMPLATE_ID));
        assertNotNull(resp.model().get("bangumis"));
        verify(templateNameResolver).resolveTemplateNameOrDefault(any(), eq("bangumis"));
    }

    @Test
    void fallsBackToPluginTemplateWhenThemeTemplateMissing() {
        String pluginTemplate = "plugin:plugin-bilibili-bangumi:bangumis";
        when(templateNameResolver.resolveTemplateNameOrDefault(any(), eq("bangumis")))
            .thenReturn(Mono.just(pluginTemplate));
        when(finder.list(2, 3, 2, 12, false))
            .thenReturn(Mono.just(new BangumiListResult(List.of(), 2, 12, 30, 2, 3, false)));

        ServerRequest req = ServerRequest.create(
            MockServerWebExchange.from(MockServerHttpRequest.get("/bangumis/page/2?typeNum=2&status=3&size=12")),
            HandlerStrategies.withDefaults().messageReaders()
        );
        var handler = router.route(req).block();
        assertNotNull(handler);
        RenderingResponse resp = (RenderingResponse) handler.handle(req).block();
        assertNotNull(resp);
        assertEquals(200, resp.statusCode().value());
        assertEquals(pluginTemplate, resp.name());
        assertEquals("bangumis", resp.model().get(ModelConst.TEMPLATE_ID));

        BangumiListResult model = (BangumiListResult) resp.model().get("bangumis");
        assertEquals("/bangumis/page/1?typeNum=2&status=3&size=12", model.getPrevUrl());
        assertEquals("/bangumis/page/3?typeNum=2&status=3&size=12", model.getNextUrl());
    }

    @Test
    void parsesQueryPageAndConfiguredPageSizeOnBaseRoute() {
        when(templateNameResolver.resolveTemplateNameOrDefault(any(), eq("bangumis")))
            .thenReturn(Mono.just("bangumis"));
        when(finder.list(1, 2, 3, 20, true))
            .thenReturn(Mono.just(new BangumiListResult(List.of(), 3, 20, 100, 1, 2, true)));

        ServerRequest req = ServerRequest.create(
            MockServerWebExchange.from(MockServerHttpRequest.get("/bangumis")
                .queryParam("page", "3")
                .queryParam("typeNum", "1")
                .queryParam("status", "2")
                .queryParam("size", " ")),
            HandlerStrategies.withDefaults().messageReaders()
        );
        var handler = router.route(req).block();
        assertNotNull(handler);
        RenderingResponse resp = (RenderingResponse) handler.handle(req).block();
        assertNotNull(resp);
        BangumiListResult model = (BangumiListResult) resp.model().get("bangumis");
        assertEquals(20, model.getSize());
        assertTrue(model.isSizeFromConfig());
        assertEquals("/bangumis/page/2?typeNum=1&status=2", model.getPrevUrl());
        assertEquals("/bangumis/page/4?typeNum=1&status=2", model.getNextUrl());
    }

    @Test
    void defaultFallbackTemplateIsSelfContainedWithoutHalo226LayoutDependency() throws Exception {
        Path tpl = Path.of("src/main/resources/templates/bangumis.html");
        assertTrue(Files.exists(tpl), "插件必须自带默认兜底模板 templates/bangumis.html");
        String content = Files.readString(tpl);
        assertFalse(content.contains("layout :: html"), "不得强依赖 Halo 2.26+ 的 layout :: html");
        assertFalse(content.contains("<script"), "默认模板无需外部脚本");
        assertTrue(content.contains("prefers-color-scheme: dark"), "默认模板应支持暗色模式");
        assertTrue(content.contains("referrerpolicy=\"no-referrer\""));
        assertTrue(content.contains("rel=\"noopener noreferrer\""));
    }
}
