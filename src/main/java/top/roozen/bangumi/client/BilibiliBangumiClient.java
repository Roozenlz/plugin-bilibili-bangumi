package top.roozen.bangumi.client;

import io.netty.channel.ChannelOption;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.util.retry.Retry;
import top.roozen.bangumi.client.BilibiliApiException.ErrorKind;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;

@Component
public class BilibiliBangumiClient implements IBilibiliBangumiClient {

    public static final Pattern VALID_VMID_PATTERN = Pattern.compile("^[1-9]\\d{0,19}$");

    private static final String DEFAULT_BASE_URL = "https://api.bilibili.com";
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private static final Duration DEFAULT_RESPONSE_TIMEOUT = Duration.ofSeconds(8);
    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(1);
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final String BILI_API_PATH =
        "/x/space/bangumi/follow/list?type={typeNum}&follow_status={status}&vmid={vmid}&ps={ps}&pn={pn}";

    private final WebClient webClient;
    private final Duration requestTimeout;
    private final Duration attemptTimeout;
    private final int maxRetries;
    private final Duration retryBackoff;

    public BilibiliBangumiClient() {
        this(DEFAULT_BASE_URL, DEFAULT_REQUEST_TIMEOUT, DEFAULT_RESPONSE_TIMEOUT, DEFAULT_MAX_RETRIES, DEFAULT_RETRY_BACKOFF);
    }

    public BilibiliBangumiClient(String baseUrl, Duration requestTimeout) {
        this(baseUrl, requestTimeout, minDuration(requestTimeout, DEFAULT_RESPONSE_TIMEOUT), DEFAULT_MAX_RETRIES, DEFAULT_RETRY_BACKOFF);
    }

    public BilibiliBangumiClient(String baseUrl, Duration requestTimeout, Duration attemptTimeout, int maxRetries, Duration retryBackoff) {
        this.requestTimeout = requestTimeout;
        this.attemptTimeout = attemptTimeout;
        this.maxRetries = Math.max(0, maxRetries);
        this.retryBackoff = retryBackoff == null ? Duration.ZERO : retryBackoff;
        HttpClient httpClient = HttpClient.create()
            .followRedirect(false)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
            .responseTimeout(minDuration(this.attemptTimeout, DEFAULT_RESPONSE_TIMEOUT))
            .headers(h -> {
                h.set(HttpHeaders.USER_AGENT, USER_AGENT);
                h.set(HttpHeaders.REFERER, "https://www.bilibili.com/");
            });
        this.webClient = WebClient.builder()
            .baseUrl(baseUrl)
            .clientConnector(new ReactorClientHttpConnector(httpClient))
            .codecs(c -> c.defaultCodecs().maxInMemorySize(MAX_RESPONSE_BYTES))
            .build();
    }

    public static boolean isValidVmid(String vmid) {
        return vmid != null && VALID_VMID_PATTERN.matcher(vmid.trim()).matches();
    }

    @Override
    public Mono<BilibiliApiResponse.DataNode> listBiliBangumiByPage(BilibiliBangumiRequest request) {
        String vmid = request != null && request.getVmid() != null ? request.getVmid().trim() : "";
        if (!isValidVmid(vmid)) {
            return Mono.error(new BilibiliApiException(
                ErrorKind.PERMANENT_CONFIG_ERROR,
                null,
                null,
                "请先在插件基本设置中配置有效的纯数字 B站 UID（1-20 位，不以 0 开头）"
            ));
        }

        Mono<BilibiliApiResponse.DataNode> singleAttempt = Mono.defer(() -> webClient.get()
            .uri(BILI_API_PATH,
                request.getTypeNum(),
                request.getStatus(),
                vmid,
                request.getPs(),
                request.getPn())
            .retrieve()
            .onStatus(HttpStatusCode::is3xxRedirection, resp ->
                Mono.error(new BilibiliApiException(
                    ErrorKind.PERMANENT_CONFIG_ERROR,
                    null,
                    resp.statusCode().value(),
                    "Bilibili upstream redirected unexpectedly (HTTP " + resp.statusCode().value() + ")"
                )))
            .onStatus(HttpStatusCode::isError, resp ->
                Mono.error(classifyHttpStatus(resp.statusCode().value())))
            .bodyToMono(BilibiliApiResponse.class)
            .switchIfEmpty(Mono.error(new BilibiliApiException(
                ErrorKind.TRANSIENT, null, null, "Bilibili API returned empty response")))
            .flatMap(this::validateAndExtractData)
            .timeout(attemptTimeout));

        if (maxRetries > 0) {
            singleAttempt = singleAttempt.retryWhen(
                Retry.backoff(maxRetries, retryBackoff)
                    .maxBackoff(retryBackoff.multipliedBy(2))
                    .jitter(0.0)
                    .filter(BilibiliBangumiClient::isRetryableThrowable)
                    .onRetryExhaustedThrow((spec, signal) -> signal.failure())
            );
        }

        return singleAttempt
            .timeout(requestTimeout)
            .onErrorMap(e -> !(e instanceof BilibiliApiException), BilibiliBangumiClient::wrapUnexpectedError);
    }

    private Mono<BilibiliApiResponse.DataNode> validateAndExtractData(BilibiliApiResponse resp) {
        if (resp.getCode() == null) {
            return Mono.error(new BilibiliApiException(
                ErrorKind.TRANSIENT, null, null, "Bilibili API response missing code field"));
        }
        int code = resp.getCode();
        if (code != 0) {
            return Mono.error(classifyBusinessCode(code, resp.getMessage()));
        }
        if (resp.getData() == null) {
            return Mono.error(new BilibiliApiException(
                ErrorKind.TRANSIENT, 0, null, "Bilibili API returned empty data node"));
        }
        return Mono.just(resp.getData());
    }

    private static BilibiliApiException classifyHttpStatus(int status) {
        if (status == 412 || status == 429) {
            return new BilibiliApiException(ErrorKind.RATE_LIMITED, null, status, "Bilibili HTTP status " + status + " (rate limited)");
        }
        if (status == 408 || status >= 500) {
            return new BilibiliApiException(ErrorKind.TRANSIENT, null, status, "Bilibili HTTP status " + status);
        }
        return new BilibiliApiException(ErrorKind.PERMANENT_CONFIG_ERROR, null, status, "Bilibili HTTP status " + status);
    }

    private static BilibiliApiException classifyBusinessCode(int code, String message) {
        String safeMsg = message == null ? "" : message;
        if (code == -352 || code == -412 || code == -509) {
            return new BilibiliApiException(ErrorKind.RATE_LIMITED, code, null, "Bilibili API code=" + code + ", message=" + safeMsg);
        }
        if (code == -400 || code == 53013) {
            return new BilibiliApiException(ErrorKind.PERMANENT_CONFIG_ERROR, code, null, "Bilibili API code=" + code + ", message=" + safeMsg);
        }
        return new BilibiliApiException(ErrorKind.TRANSIENT, code, null, "Bilibili API code=" + code + ", message=" + safeMsg);
    }

    private static boolean isRetryableThrowable(Throwable e) {
        if (e instanceof BilibiliApiException be) {
            return be.isRetryable();
        }
        if (e instanceof DecodingException) {
            return false;
        }
        if (e instanceof TimeoutException || e instanceof IOException || e instanceof WebClientRequestException) {
            return true;
        }
        String name = e.getClass().getSimpleName();
        return name.contains("Timeout") || name.contains("PrematureClose") || name.contains("ClosedChannel");
    }

    private static BilibiliApiException wrapUnexpectedError(Throwable e) {
        if (e instanceof TimeoutException) {
            return new BilibiliApiException(ErrorKind.TRANSIENT, null, null, "Bilibili API request timed out", e);
        }
        if (e instanceof DecodingException) {
            return new BilibiliApiException(ErrorKind.TRANSIENT, null, null, "Bilibili API response decoding failed", e);
        }
        return new BilibiliApiException(ErrorKind.TRANSIENT, null, null, "Bilibili API transport error", e);
    }

    private static Duration minDuration(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
