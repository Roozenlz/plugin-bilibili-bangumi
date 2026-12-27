package top.roozen.bangumi.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;

class BilibiliBangumiClientTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> userAgent = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/x/space/bangumi/follow/list", ex -> {
            userAgent.set(ex.getRequestHeaders().getFirst("User-Agent"));
            String q = ex.getRequestURI().getQuery();
            String body;
            int status = 200;
            if (q != null && q.contains("pn=2")) {
                body = "{\"code\":-352,\"message\":\"risk\",\"data\":null}";
            } else if (q != null && q.contains("pn=3")) {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                body = "{\"code\":0,\"data\":{\"total\":0,\"list\":[]}}";
            } else {
                body = "{\"code\":0,\"message\":\"OK\",\"data\":{\"total\":1,\"list\":[{\"media_id\":4313822,\"title\":\"测试\",\"follow_status\":2}]}}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() { server.stop(0); }

    @Test
    void validatesBusinessCodeSendsUserAgentAndTimesOut() {
        BilibiliBangumiClient client = new BilibiliBangumiClient(baseUrl, Duration.ofMillis(500));
        BilibiliApiResponse.DataNode ok = client.listBiliBangumiByPage(
            BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(1).build()).block(Duration.ofSeconds(5));
        assertNotNull(ok);
        assertEquals(1, ok.getList().size());
        assertEquals(2, ok.getList().get(0).getFollowStatus());
        assertNotNull(userAgent.get());
        assertTrue(userAgent.get().startsWith("Mozilla/5.0"), "必须携带浏览器 User-Agent");

        BilibiliApiException bizErr = assertThrows(BilibiliApiException.class, () ->
            client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(2).build()).block(Duration.ofSeconds(5)));
        assertTrue(bizErr.getMessage().contains("-352"));

        long t0 = System.currentTimeMillis();
        assertThrows(Exception.class, () ->
            client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(3).build()).block(Duration.ofSeconds(5)));
        long elapsed = System.currentTimeMillis() - t0;
        assertTrue(elapsed < 1400, "超时必须及时生效，实测耗时 " + elapsed + "ms");
    }
}
