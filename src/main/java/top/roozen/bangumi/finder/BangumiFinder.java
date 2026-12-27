package top.roozen.bangumi.finder;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import run.halo.app.theme.finders.Finder;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BangumiListResult;
import top.roozen.bangumi.service.BangumiQueryService;

/**
 * 旧版兼容 Finder（bangumiFinder）：公开签名与参数校验行为与历史版本一致，
 * 内部统一委托给本地查询服务，只读本地 SQLite，不访问外部网络。
 */
@Finder("bangumiFinder")
public class BangumiFinder {

    private static final Duration LEGACY_BLOCK_TIMEOUT = Duration.ofSeconds(5);
    private final BangumiQueryService queryService;

    public BangumiFinder(BangumiQueryService queryService) {
        this.queryService = queryService;
    }

    public List<Bangumi> getBiliData(int typeNum, int status, int ps, int pn) {
        return queryService.legacyGetBiliData(typeNum, status, ps, pn).block(LEGACY_BLOCK_TIMEOUT);
    }

    public List<Bangumi> getBiliDataAll(int typeNum, int status) {
        return queryService.legacyGetBiliDataAll(typeNum, status).block(LEGACY_BLOCK_TIMEOUT);
    }

    public Integer getDataTotal(int typeNum, int status) {
        return queryService.legacyGetDataTotal(typeNum, status).block(LEGACY_BLOCK_TIMEOUT);
    }

    public Mono<BangumiListResult> list(Map<String, Object> params) {
        Map<String, Object> safe = params == null ? Map.of() : params;
        int typeNum = BangumiQueryService.toInt(safe.get("typeNum"), 1);
        int status = BangumiQueryService.toInt(safe.get("status"), 0);
        int page = BangumiQueryService.toInt(safe.get("page"), 1);
        int size = BangumiQueryService.toInt(safe.get("size"), 10);
        if (!validateParams(typeNum, status, page, size)) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Invalid parameters"));
        }
        return list(typeNum, status, page, size, true);
    }

    public Mono<BangumiListResult> list(int typeNum, int status, int page, int size) {
        return list(typeNum, status, page, size, true);
    }

    public Mono<BangumiListResult> list(int typeNum, int status, int page, int size, boolean sizeFromConfig) {
        if (!validateParams(typeNum, status, page, size)) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Invalid parameters"));
        }
        return queryService.legacyList(typeNum, status, page, size, sizeFromConfig);
    }

    private static boolean validateParams(int typeNum, int status, int page, int size) {
        if (typeNum != 1 && typeNum != 2) return false;
        if (status < 0 || status > 3) return false;
        return page >= 1 && size >= 1;
    }
}
