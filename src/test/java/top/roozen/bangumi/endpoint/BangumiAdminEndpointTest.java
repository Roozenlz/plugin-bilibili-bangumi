package top.roozen.bangumi.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import top.roozen.bangumi.service.BangumiSyncScheduler;
import top.roozen.bangumi.service.BangumiSyncService;
import top.roozen.bangumi.sqlite.BangumiStore;
import top.roozen.bangumi.sqlite.StorageUnavailableException;
import top.roozen.bangumi.vo.BangumiAdminItemVo;

class BangumiAdminEndpointTest {

    private BangumiStore store;
    private BangumiSyncService syncService;
    private BangumiSyncScheduler syncScheduler;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        store = mock(BangumiStore.class);
        syncService = mock(BangumiSyncService.class);
        syncScheduler = mock(BangumiSyncScheduler.class);
        BangumiAdminEndpoint endpoint = new BangumiAdminEndpoint(store, syncService, syncScheduler);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void saveMarkMapsInvalidPayloadAndDomainExceptionsToProperHttpStatuses() {
        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .exchange()
            .expectStatus().isBadRequest();

        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 9, "mediaId", "m1"))
            .exchange()
            .expectStatus().isBadRequest();

        when(store.saveMark(eq(1), eq("too-long"), any(), any(), anyBoolean()))
            .thenThrow(new IllegalArgumentException("个人评分长度不能超过 20 个字符"));
        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 1, "mediaId", "too-long", "myScore", "x".repeat(25)))
            .exchange()
            .expectStatus().isBadRequest();

        when(store.saveMark(eq(1), eq("missing"), any(), any(), anyBoolean()))
            .thenThrow(new NoSuchElementException("条目不存在或已被远端移除: missing"));
        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 1, "mediaId", "missing", "myScore", "9"))
            .exchange()
            .expectStatus().isNotFound();

        when(store.saveMark(eq(1), eq("offline"), any(), any(), anyBoolean()))
            .thenThrow(new StorageUnavailableException("db down"));
        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 1, "mediaId", "offline", "myScore", "9"))
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        doThrow(new IllegalStateException("SQLITE_CORRUPT internal detail"))
            .when(store).saveMark(eq(1), eq("broken-tx"), any(), any(), anyBoolean());
        String body = client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 1, "mediaId", "broken-tx", "myScore", "9"))
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();
        assertTrue(body == null || !body.contains("SQLITE_CORRUPT"), "500 响应不应透传底层数据库异常细节");

        BangumiAdminItemVo ok = BangumiAdminItemVo.builder()
            .id("ok1").typeNum(1).title("测试").myScore(null).myRemark(null).hidden(false).build();
        doReturn(ok).when(store).saveMark(eq(1), eq("ok1"), isNull(), isNull(), eq(false));
        client.put().uri("/bangumis/mark")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("typeNum", 1, "mediaId", "ok1", "hidden", false))
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.id").isEqualTo("ok1");
    }

    @Test
    void listAndStatsMapStorageUnavailableAndIllegalState() {
        doThrow(new StorageUnavailableException("db down"))
            .when(store).listAdmin(anyInt(), anyInt(), anyString(), anyString(), anyString(), anyInt(), anyInt());
        client.get().uri("/bangumis")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        doThrow(new IllegalStateException("internal sql error"))
            .when(store).listAdmin(anyInt(), anyInt(), anyString(), anyString(), anyString(), anyInt(), anyInt());
        client.get().uri("/bangumis")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        when(syncService.loadSettings())
            .thenReturn(Mono.just(new BangumiSyncService.BaseSettings("1", true, 10, 30)));
        doThrow(new StorageUnavailableException("db down")).when(store).adminStats();
        client.get().uri("/bangumis/admin-stats")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        doThrow(new IllegalStateException("internal sql error")).when(store).adminStats();
        client.get().uri("/bangumis/admin-stats")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        doReturn(new BangumiStore.AdminPage(List.of(), 0L))
            .when(store).listAdmin(anyInt(), anyInt(), anyString(), anyString(), anyString(), anyInt(), anyInt());
        client.get().uri("/bangumis")
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.total").isEqualTo(0);
    }
}
