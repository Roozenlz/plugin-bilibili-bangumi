package top.roozen.bangumi.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.plugin.ReactiveSettingFetcher;
import top.roozen.bangumi.client.BilibiliApiException;
import top.roozen.bangumi.client.BilibiliBangumiClient;
import top.roozen.bangumi.client.IBilibiliBangumiClient;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BangumiConverter;
import top.roozen.bangumi.model.BilibiliApiResponse;
import top.roozen.bangumi.request.BilibiliBangumiRequest;
import top.roozen.bangumi.sqlite.BangumiStore;

@Slf4j
@Service
public class BangumiSyncService implements DisposableBean {

    public static final int PAGE_SIZE = 30;
    public static final int MAX_PAGES = 200;
    private static final Duration PAGE_DELAY = Duration.ofMillis(250);
    private static final Duration TYPE_TIMEOUT = Duration.ofSeconds(90);

    private final IBilibiliBangumiClient client;
    private final ReactiveSettingFetcher settingFetcher;
    private final BangumiStore store;
    private final AtomicBoolean syncing = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public BangumiSyncService(IBilibiliBangumiClient client, ReactiveSettingFetcher settingFetcher, BangumiStore store) {
        this.client = client;
        this.settingFetcher = settingFetcher;
        this.store = store;
    }

    public boolean isSyncing() {
        return syncing.get();
    }

    boolean isClosed() {
        return closed.get();
    }

    @Override
    public void destroy() {
        if (closed.compareAndSet(false, true)) {
            log.info("[Bangumi] 同步服务正在关闭，已拒绝后续同步任务");
        }
    }

    public record BaseSettings(String vmid, boolean useThumbnail, int pageSize, int syncIntervalMinutes) {
        public static BaseSettings from(Map<?, ?> m) {
            Map<?, ?> safe = m == null ? Map.of() : m;
            Object vmidObj = safe.get("vmid");
            String vmid = vmidObj == null ? "" : vmidObj.toString().trim();
            boolean disableThumb = boolValue(safe.get("enable_cover_thumbnail"), false);
            int pageSize = clamp(intValue(safe.get("pageSize"), 10), 1, 100);
            boolean syncEnabled = boolValue(safe.get("sync_enabled"), true);
            int interval = resolveIntervalMinutes(safe, syncEnabled);
            return new BaseSettings(vmid, !disableThumb, pageSize, interval);
        }

        /** 解析自动同步有效间隔（分钟）：0 表示关闭自动同步；支持分钟/小时/天单位并收敛到 5~43200 分钟。 */
        public static int resolveIntervalMinutes(Map<?, ?> safe, boolean syncEnabled) {
            if (!syncEnabled) return 0;
            Object valueObj = safe.get("sync_interval_value");
            if (valueObj != null) {
                int val = intValue(valueObj, 30);
                String unit = safe.get("sync_interval_unit") == null ? "minute" : safe.get("sync_interval_unit").toString().trim();
                long factor = switch (unit) {
                    case "hour" -> 60L;
                    case "day" -> 1440L;
                    default -> 1L;
                };
                long mins = (long) Math.max(val, 1) * factor;
                return (int) Math.max(5L, Math.min(43_200L, mins));
            }
            int legacy = intValue(safe.get("sync_interval_minutes"), 30);
            return legacy <= 0 ? 0 : clamp(legacy, 5, 43_200);
        }

        private static boolean boolValue(Object o, boolean def) {
            if (o instanceof Boolean b) return b;
            if (o != null) return Boolean.parseBoolean(o.toString());
            return def;
        }

        private static int intValue(Object o, int def) {
            if (o instanceof Number n) return n.intValue();
            if (o != null) return NumberUtils.toInt(o.toString(), def);
            return def;
        }

        private static int clamp(int v, int min, int max) {
            return Math.max(min, Math.min(max, v));
        }
    }

    public record SyncTypeOutcome(int typeNum, boolean success, int count, String message, String errorKind) {
        public SyncTypeOutcome(int typeNum, boolean success, int count, String message) {
            this(typeNum, success, count, message, null);
        }
    }

    public record SyncReport(boolean triggered, List<SyncTypeOutcome> outcomes, long durationMs, String message) {
        public boolean allSuccess() {
            if (!triggered || outcomes.isEmpty()) return false;
            for (SyncTypeOutcome o : outcomes) if (!o.success()) return false;
            return true;
        }
    }

    public Mono<BaseSettings> loadSettings() {
        return settingFetcher.fetch("base", Map.class)
            .map(BaseSettings::from)
            .defaultIfEmpty(BaseSettings.from(Map.of()));
    }

    /**
     * 非阻塞触发一次全量同步（追番 + 追剧）。任一类型任一分页失败时，该类型完全保留旧快照。
     */
    public Mono<SyncReport> syncAll() {
        if (closed.get()) {
            return Mono.just(new SyncReport(false, List.of(), 0L, "插件正在关闭，已拒绝新的同步任务"));
        }
        if (!syncing.compareAndSet(false, true)) {
            return Mono.just(new SyncReport(false, List.of(), 0L, "同步正在进行中，本次触发已合并跳过"));
        }
        long start = System.currentTimeMillis();
        return loadSettings()
            .flatMap(s -> {
                if (!BilibiliBangumiClient.isValidVmid(s.vmid())) {
                    String msg = "请先在插件基本设置中配置有效的纯数字 B站 UID（1-20 位，不以 0 开头）";
                    String kind = BilibiliApiException.ErrorKind.PERMANENT_CONFIG_ERROR.name();
                    List<SyncTypeOutcome> outcomes = List.of(
                        new SyncTypeOutcome(1, false, -1, msg, kind),
                        new SyncTypeOutcome(2, false, -1, msg, kind)
                    );
                    return Mono.just(new SyncReport(true, outcomes, System.currentTimeMillis() - start, msg));
                }
                return Flux.concat(syncType(1, s), syncType(2, s))
                    .collectList()
                    .map(outcomes -> buildReport(outcomes, System.currentTimeMillis() - start));
            })
            .onErrorResume(e -> {
                log.warn("[Bangumi] 同步流程异常: {}", e.toString());
                String msg = formatOutcomeError(e);
                return Mono.just(new SyncReport(true, List.of(), System.currentTimeMillis() - start, msg));
            })
            .doFinally(sig -> syncing.set(false));
    }

    private SyncReport buildReport(List<SyncTypeOutcome> outcomes, long durationMs) {
        boolean allOk = !outcomes.isEmpty() && outcomes.stream().allMatch(SyncTypeOutcome::success);
        if (allOk) {
            return new SyncReport(true, outcomes, durationMs, "完成");
        }
        List<SyncTypeOutcome> failed = outcomes.stream().filter(o -> !o.success()).toList();
        long distinctMessages = failed.stream().map(SyncTypeOutcome::message).distinct().count();
        String summary;
        if (distinctMessages == 1 && !failed.isEmpty()) {
            summary = failed.get(0).message();
        } else {
            summary = failed.stream()
                .map(o -> (o.typeNum() == 2 ? "追剧：" : "追番：") + o.message())
                .reduce((a, b) -> a + "；" + b)
                .orElse("同步未完成，已保留原有本地缓存");
        }
        return new SyncReport(true, outcomes, durationMs, summary);
    }

    private Mono<SyncTypeOutcome> syncType(int typeNum, BaseSettings settings) {
        Mono<BangumiListFetch> fetch = Mono.defer(() -> fetchAllPages(typeNum, settings))
            .timeout(TYPE_TIMEOUT);
        return fetch
            .flatMap(result -> persistSnapshot(typeNum, settings.vmid(), result.items())
                .map(count -> {
                    log.info("[Bangumi] 本地缓存同步成功 typeNum={}, items={}", typeNum, count);
                    return new SyncTypeOutcome(typeNum, true, count, "ok", null);
                }))
            .onErrorResume(e -> {
                String errorKind = extractErrorKind(e);
                String safeReason = formatOutcomeError(e);
                log.warn("[Bangumi] 同步失败 typeNum={}, kind={}，已保留原有本地缓存: {}", typeNum, errorKind, safeMsg(e));
                return Mono.just(new SyncTypeOutcome(typeNum, false, -1, safeReason, errorKind));
            });
    }

    private record BangumiListFetch(List<Bangumi> items) {}

    private Mono<BangumiListFetch> fetchAllPages(int typeNum, BaseSettings settings) {
        BilibiliBangumiRequest firstReq = buildRequest(typeNum, settings.vmid(), 1);
        return client.listBiliBangumiByPage(firstReq).flatMap(first -> {
            if (first == null) {
                return Mono.error(new BilibiliApiException(
                    BilibiliApiException.ErrorKind.TRANSIENT, null, null, "上游返回空数据节点，已保留原有本地缓存"));
            }
            int total = first.getTotal();
            if (total < 0) {
                return Mono.error(new BilibiliApiException(
                    BilibiliApiException.ErrorKind.TRANSIENT, null, null, "上游返回异常总数，已保留原有本地缓存"));
            }
            List<Bangumi> firstItems = convertItems(first.getList(), settings.useThumbnail(), typeNum);
            if (total == 0) {
                return Mono.just(new BangumiListFetch(dedupe(firstItems)));
            }
            if (firstItems.isEmpty()) {
                return Mono.error(new BilibiliApiException(
                    BilibiliApiException.ErrorKind.TRANSIENT, null, null,
                    "上游返回总数 " + total + " 但列表为空，疑似响应结构变化，已保留原有本地缓存"));
            }
            int requiredPages = (int) Math.ceil(total / (double) PAGE_SIZE);
            if (requiredPages > MAX_PAGES) {
                return Mono.error(new BilibiliApiException(
                    BilibiliApiException.ErrorKind.TRANSIENT, null, null,
                    "达到分页上限（" + MAX_PAGES + " 页），总数 " + total + " 超出单次抓取范围，已保留原有本地缓存"));
            }
            if (requiredPages <= 1) {
                return Mono.just(new BangumiListFetch(dedupe(firstItems)));
            }
            return Flux.range(2, requiredPages - 1)
                .concatMap(pn -> client.listBiliBangumiByPage(buildRequest(typeNum, settings.vmid(), pn))
                    .delayElement(PAGE_DELAY))
                .collectList()
                .flatMap(pages -> {
                    List<Bangumi> merged = new ArrayList<>(firstItems);
                    for (BilibiliApiResponse.DataNode page : pages) {
                        merged.addAll(convertItems(page != null ? page.getList() : null, settings.useThumbnail(), typeNum));
                    }
                    List<Bangumi> deduped = dedupe(merged);
                    if (deduped.isEmpty()) {
                        return Mono.error(new BilibiliApiException(
                            BilibiliApiException.ErrorKind.TRANSIENT, null, null,
                            "分页抓取解析结果为空，已保留原有本地缓存"));
                    }
                    if (total >= PAGE_SIZE && deduped.size() < total * 0.8) {
                        log.warn("[Bangumi] 上游声明总数 {} 但去重后仅抓取 {} 条，疑似缺页或字段异常 typeNum={}，已保留原有本地缓存",
                            total, deduped.size(), typeNum);
                        return Mono.error(new BilibiliApiException(
                            BilibiliApiException.ErrorKind.TRANSIENT, null, null,
                            "上游分页数据明显不完整（声明 " + total + " 条，实际抓取去重后 " + deduped.size() + " 条），已保留原有本地缓存"));
                    }
                    return Mono.just(new BangumiListFetch(deduped));
                });
        });
    }

    private static String extractErrorKind(Throwable e) {
        if (e instanceof BilibiliApiException be) {
            return be.getKind().name();
        }
        return BilibiliApiException.ErrorKind.TRANSIENT.name();
    }

    private static String formatOutcomeError(Throwable e) {
        if (e instanceof BilibiliApiException be) {
            return switch (be.getKind()) {
                case RATE_LIMITED -> {
                    String codeInfo = be.getApiCode() != null ? "（错误码 " + be.getApiCode() + "）"
                        : (be.getHttpStatus() != null ? "（HTTP " + be.getHttpStatus() + "）" : "");
                    yield "触发 B站风控限流" + codeInfo + "，已保留原有本地缓存并进入冷却期";
                }
                case PERMANENT_CONFIG_ERROR -> {
                    if (Integer.valueOf(53013).equals(be.getApiCode())) {
                        yield "B站隐私设置未公开追番追剧（错误码 53013），请在隐私设置开启后重试";
                    }
                    if (Integer.valueOf(-400).equals(be.getApiCode())) {
                        yield "B站请求参数或 UID 无效（错误码 -400），请检查插件设置中的 B站 UID";
                    }
                    if (be.getApiCode() == null && be.getHttpStatus() == null) {
                        yield "请先在插件基本设置中配置有效的纯数字 B站 UID（1-20 位，不以 0 开头）";
                    }
                    String codeInfo = be.getApiCode() != null ? "错误码 " + be.getApiCode() : "HTTP " + be.getHttpStatus();
                    yield "配置或上游权限异常（" + codeInfo + "），请检查插件设置后重试";
                }
                case TRANSIENT -> {
                    String msg = be.getMessage();
                    if (msg != null && (msg.contains("已保留原有本地缓存") || msg.contains("达到分页上限"))) {
                        yield msg;
                    }
                    if (be.getHttpStatus() != null) {
                        yield "上游接口暂时不可用（HTTP " + be.getHttpStatus() + "），已保留原有本地缓存";
                    }
                    if (be.getApiCode() != null) {
                        yield "上游接口返回异常（错误码 " + be.getApiCode() + "），已保留原有本地缓存";
                    }
                    yield "网络或上游服务暂时异常，已保留原有本地缓存";
                }
            };
        }
        if (e instanceof TimeoutException) {
            return "同步超时，已保留原有本地缓存";
        }
        return "同步失败，已保留原有本地缓存，请稍后重试或查看服务端日志";
    }

    private Mono<Integer> persistSnapshot(int typeNum, String vmid, List<Bangumi> items) {
        return Mono.fromCallable(() -> {
            if (closed.get()) {
                throw new IllegalStateException("插件正在关闭，已取消写入本地快照");
            }
            store.replaceSnapshot(typeNum, vmid, items);
            return items.size();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static BilibiliBangumiRequest buildRequest(int typeNum, String vmid, int pn) {
        return BilibiliBangumiRequest.builder()
            .vmid(vmid)
            .typeNum(typeNum)
            .status(0)
            .ps(PAGE_SIZE)
            .pn(pn)
            .build();
    }

    private static List<Bangumi> convertItems(List<BilibiliApiResponse.BilibiliBangumiItem> items, boolean useThumbnail, int typeNum) {
        List<Bangumi> out = new ArrayList<>();
        if (items == null) return out;
        for (BilibiliApiResponse.BilibiliBangumiItem item : items) {
            if (item != null && item.getMediaId() != null) {
                out.add(BangumiConverter.toBangumi(item, useThumbnail, typeNum));
            }
        }
        return out;
    }

    private static List<Bangumi> dedupe(List<Bangumi> items) {
        Map<String, Bangumi> map = new LinkedHashMap<>();
        for (Bangumi b : items) map.put(b.getSpec().getId(), b);
        return new ArrayList<>(map.values());
    }

    private static String safeMsg(Throwable e) {
        if (e == null) return "unknown";
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }
}
