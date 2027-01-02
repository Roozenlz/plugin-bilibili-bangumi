package top.roozen.bangumi.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;

class BilibiliBangumiClientTest {

    private HttpServer server;
    private ExecutorService executor;
    private String baseUrl;
    private final AtomicReference<String> userAgent = new AtomicReference<>();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger redirectTargetHits = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        requestCount.set(0);
        redirectTargetHits.set(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/redirect-target", ex -> {
            redirectTargetHits.incrementAndGet();
            byte[] bytes = "{\"code\":0,\"data\":{\"total\":0,\"list\":[]}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.createContext("/x/space/bangumi/follow/list", ex -> {
            int attempt = requestCount.incrementAndGet();
            userAgent.set(ex.getRequestHeaders().getFirst("User-Agent"));
            String q = ex.getRequestURI().getQuery();
            String body = "";
            int status = 200;
            if (q != null && q.contains("pn=2")) {
                body = "{\"code\":-352,\"message\":\"risk\",\"data\":null}";
            } else if (q != null && q.contains("pn=3")) {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                body = "{\"code\":0,\"data\":{\"total\":0,\"list\":[]}}";
            } else if (q != null && q.contains("pn=4")) {
                body = "{\"message\":\"missing code\",\"data\":{\"total\":0,\"list\":[]}}";
            } else if (q != null && q.contains("pn=5")) {
                status = 412;
                body = "precondition failed";
            } else if (q != null && q.contains("pn=6")) {
                body = "{\"code\":53013,\"message\":\"privacy\",\"data\":null}";
            } else if (q != null && q.contains("pn=7")) {
                body = "{\"code\":-400,\"message\":\"bad req\",\"data\":null}";
            } else if (q != null && q.contains("pn=8")) {
                if (attempt < 3) {
                    status = 503;
                    body = "unavailable";
                } else {
                    body = "{\"code\":0,\"data\":{\"total\":1,\"list\":[{\"media_id\":\"8\",\"title\":\"retry-ok\",\"follow_status\":2}]}}";
                }
            } else if (q != null && q.contains("pn=9")) {
                if (attempt == 1) {
                    try { Thread.sleep(700); } catch (InterruptedException ignored) {}
                }
                body = "{\"code\":0,\"data\":{\"total\":1,\"list\":[{\"media_id\":\"9\",\"title\":\"timeout-retry-ok\",\"follow_status\":2}]}}";
            } else if (q != null && q.contains("pn=10")) {
                status = 302;
                ex.getResponseHeaders().set("Location", "/redirect-target");
                ex.sendResponseHeaders(status, -1);
                ex.close();
                return;
            } else if (q != null && q.contains("pn=11")) {
                status = 429;
                body = "too many requests";
            } else if (q != null && q.contains("pn=12")) {
                body = "{\"code\":-509,\"message\":\"too frequent\",\"data\":null}";
            } else {
                body = "{\"code\":0,\"message\":\"OK\",\"data\":{\"total\":1,\"list\":[{\"media_id\":4313822,\"title\":\"测试\",\"follow_status\":2}]}}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        if (executor != null) {
            executor.shutdownNow();
        }
    }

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
        assertEquals(BilibiliApiException.ErrorKind.RATE_LIMITED, bizErr.getKind());
        assertEquals(-352, bizErr.getApiCode());

        long t0 = System.currentTimeMillis();
        assertThrows(Exception.class, () ->
            client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(3).build()).block(Duration.ofSeconds(5)));
        long elapsed = System.currentTimeMillis() - t0;
        assertTrue(elapsed < 1400, "超时必须及时生效，实测耗时 " + elapsed + "ms");
    }

    @Test
    void rejectsMissingCodeInvalidVmidRedirectsAndNonRetryableErrors() {
        BilibiliBangumiClient client = new BilibiliBangumiClient(baseUrl, Duration.ofSeconds(3), Duration.ofSeconds(2), 2, Duration.ofMillis(20));

        for (String badVmid : new String[] {"", "   ", "0", "abc", "123abc", "-1"}) {
            requestCount.set(0);
            BilibiliApiException err = assertThrows(BilibiliApiException.class, () ->
                client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid(badVmid).ps(30).pn(1).build())
                    .block(Duration.ofSeconds(3)));
            assertEquals(BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR, err.getKind());
            assertEquals(0, requestCount.get(), "非法 vmid 不得发出任何 HTTP 请求: " + badVmid);
        }

        requestCount.set(0);
        BilibiliApiException missingCode = assertThrows(BilibiliApiException.class, () ->
            client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(4).build())
                .block(Duration.ofSeconds(3)));
        assertTrue(missingCode.getMessage().contains("missing code"));

        // HTTP 412 / 429 / -352: RATE_LIMITED, 0 retries
        for (int pn : new int[] {2, 5, 11, 12}) {
            requestCount.set(0);
            BilibiliApiException err = assertThrows(BilibiliApiException.class, () ->
                client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(pn).build())
                    .block(Duration.ofSeconds(3)));
            assertEquals(BilibiliApiException.ErrorKind.RATE_LIMITED, err.getKind());
            assertFalse(err.isRetryable(), "RATE_LIMITED 不可即时重试, pn=" + pn);
            assertEquals(1, requestCount.get(), "RATE_LIMITED 不得重试, pn=" + pn);
            if (pn == 12) {
                assertEquals(-509, err.getApiCode(), "-509 请求过于频繁应归入 RATE_LIMITED");
            }
        }

        // 53013 / -400: PERMANENT_CONFIG_ERROR, 0 retries
        for (int pn : new int[] {6, 7}) {
            requestCount.set(0);
            BilibiliApiException err = assertThrows(BilibiliApiException.class, () ->
                client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(pn).build())
                    .block(Duration.ofSeconds(3)));
            assertEquals(BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR, err.getKind());
            assertEquals(1, requestCount.get(), "PERMANENT_CONFIG_ERROR 不得重试, pn=" + pn);
        }

        // 302 redirect: followRedirect(false)
        requestCount.set(0);
        redirectTargetHits.set(0);
        BilibiliApiException redirectErr = assertThrows(BilibiliApiException.class, () ->
            client.listBiliBangumiByPage(BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(10).build())
                .block(Duration.ofSeconds(3)));
        assertEquals(BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR, redirectErr.getKind());
        assertEquals(302, redirectErr.getHttpStatus());
        assertEquals(0, redirectTargetHits.get(), "绝不得跟随 HTTP 重定向");
    }

    @Test
    void retriesTransient5xxAndTimeoutWithBackoff() {
        BilibiliBangumiClient client = new BilibiliBangumiClient(baseUrl, Duration.ofSeconds(4), Duration.ofMillis(400), 2, Duration.ofMillis(30));

        requestCount.set(0);
        BilibiliApiResponse.DataNode after5xx = client.listBiliBangumiByPage(
            BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(8).build()).block(Duration.ofSeconds(4));
        assertNotNull(after5xx);
        assertEquals("8", after5xx.getList().get(0).getMediaId());
        assertEquals(3, requestCount.get());

        requestCount.set(0);
        BilibiliApiResponse.DataNode afterTimeout = client.listBiliBangumiByPage(
            BilibiliBangumiRequest.builder().typeNum(1).status(0).vmid("1").ps(30).pn(9).build()).block(Duration.ofSeconds(4));
        assertNotNull(afterTimeout);
        assertEquals("9", afterTimeout.getList().get(0).getMediaId());
        assertEquals(2, requestCount.get());
    }
}
