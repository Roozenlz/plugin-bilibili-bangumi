package top.roozen.bangumi.client;

import io.netty.channel.ChannelOption;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;

@Component
public class BilibiliBangumiClient implements IBilibiliBangumiClient {

    private static final String DEFAULT_BASE_URL = "https://api.bilibili.com";
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private final WebClient webClient;
    private final Duration requestTimeout;

    public BilibiliBangumiClient() {
        this(DEFAULT_BASE_URL, Duration.ofSeconds(12));
    }

    public BilibiliBangumiClient(String baseUrl, Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
        HttpClient httpClient = HttpClient.create()
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
            .responseTimeout(Duration.ofSeconds(8))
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

    private static final String BILI_API_PATH =
        "/x/space/bangumi/follow/list?type={typeNum}&follow_status={status}&vmid={vmid}&ps={ps}&pn={pn}";

    @Override
    public Mono<BilibiliApiResponse.DataNode> listBiliBangumiByPage(BilibiliBangumiRequest request) {
        return webClient.get()
            .uri(BILI_API_PATH,
                request.getTypeNum(),
                request.getStatus(),
                request.getVmid(),
                request.getPs(),
                request.getPn())
            .retrieve()
            .onStatus(HttpStatusCode::isError, resp ->
                Mono.error(new BilibiliApiException("Bilibili HTTP status " + resp.statusCode().value())))
            .bodyToMono(BilibiliApiResponse.class)
            .flatMap(resp -> {
                if (resp == null || resp.getCode() != 0 || resp.getData() == null) {
                    int code = resp == null ? -999 : resp.getCode();
                    String msg = resp == null ? "empty response" : resp.getMessage();
                    return Mono.error(new BilibiliApiException("Bilibili API code=" + code + ", message=" + msg));
                }
                return Mono.just(resp.getData());
            })
            .timeout(requestTimeout);
    }
}
