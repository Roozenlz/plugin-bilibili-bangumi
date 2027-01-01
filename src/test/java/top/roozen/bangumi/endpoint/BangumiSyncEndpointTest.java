package top.roozen.bangumi.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.server.HandlerStrategies;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import top.roozen.bangumi.service.BangumiSyncService;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.sqlite.StorageUnavailableException;

class BangumiSyncEndpointTest {

    private BangumiSyncService syncService;
    private BangumiStore store;
    private BangumiSyncEndpoint endpoint;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        syncService = mock(BangumiSyncService.class);
        store = mock(BangumiStore.class);
        endpoint = new BangumiSyncEndpoint(syncService, store);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void supportsBothStandardSubresourceAndLegacySyncAlias() {
        BangumiSyncService.SyncReport report = new BangumiSyncService.SyncReport(
            true,
            List.of(new BangumiSyncService.SyncTypeOutcome(1, true, 5, "ok")),
            12L,
            "完成"
        );
        when(syncService.syncAll()).thenReturn(Mono.just(report));

        client.post().uri("/bangumis/-/sync")
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.triggered").isEqualTo(true)
            .jsonPath("$.outcomes[0].count").isEqualTo(5);

        client.post().uri("/bangumis/sync")
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.triggered").isEqualTo(true)
            .jsonPath("$.outcomes[0].count").isEqualTo(5);

        verify(syncService, times(2)).syncAll();
    }

    @Test
    void sanitizes502ErrorMessageOnBothSyncPaths() {
        String sensitiveMessage = "upstream-secret-token=abc123 host=internal.db";
        when(syncService.syncAll()).thenReturn(Mono.error(new RuntimeException(sensitiveMessage)));

        for (String path : List.of("/bangumis/-/sync", "/bangumis/sync")) {
            String body = client.post().uri(path)
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.BAD_GATEWAY)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
            assertTrue(body == null || (!body.contains(sensitiveMessage) && !body.contains("upstream-secret-token")),
                "502 响应不应透传原始异常信息");

            ServerRequest req = ServerRequest.create(
                MockServerWebExchange.from(MockServerHttpRequest.post(path)),
                HandlerStrategies.withDefaults().messageReaders()
            );
            var handler = endpoint.endpoint().route(req).block();
            assertNotNull(handler);
            ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> handler.handle(req).block());
            assertEquals(HttpStatus.BAD_GATEWAY, ex.getStatusCode());
            assertNotNull(ex.getReason());
            assertFalse(ex.getReason().contains(sensitiveMessage));
            assertFalse(ex.getReason().contains("upstream-secret-token"));
            assertNull(ex.getCause(), "ResponseStatusException 不应挂载原始内部异常作为 cause");
        }
    }

    @Test
    void mapsSyncStatusErrorsSafely() {
        when(store.isAvailable()).thenReturn(true);
        when(syncService.isSyncing()).thenReturn(false);
        doThrow(new StorageUnavailableException("db down")).when(store).countTotalAll();

        client.get().uri("/bangumis/sync-status")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        doThrow(new IllegalStateException("internal sql detail")).when(store).countTotalAll();
        String body = client.get().uri("/bangumis/sync-status")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();
        assertTrue(body == null || !body.contains("internal sql detail"));
    }
}
