package top.roozen.bangumi.finder;

import java.util.Map;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import top.roozen.bangumi.vo.BangumiItemVo;
import top.roozen.bangumi.vo.BangumiOverviewVo;
import top.roozen.bangumi.vo.BangumiPageVo;
import top.roozen.bangumi.vo.BangumiStatsVo;

/**
 * 新版主题数据 Finder（bangumiV2Finder）：全部读取本地缓存，返回扁平 VO 与响应式 Mono/Flux。
 * 参数自动容错收敛，不会因模板配置越界而抛异常打断页面渲染。
 */
public interface BangumiV2Finder {

    /** 分页查询：typeNum 1追番/2追剧，status 0全部/1想看/2在看/3已看，size 自动收敛到 1..100。 */
    Mono<BangumiPageVo> list(int typeNum, int status, int page, int size);

    /** 分页查询（Map 版）：支持 page/size/typeNum/status 四个可选键，缺省为 1/12/1/0。 */
    Mono<BangumiPageVo> list(Map<String, Object> params);

    /** 获取某类型某状态下的全部本地缓存条目（按 B 站列表顺序）。 */
    Flux<BangumiItemVo> listAll(int typeNum, int status);

    /** 按 media_id 查询单条番剧，不存在返回空 Mono。 */
    Mono<BangumiItemVo> get(int typeNum, String mediaId);

    /** 一次查询同时返回追番、追剧预览列表与总量，适合首页小组件。limit 范围 1..50。 */
    Mono<BangumiOverviewVo> overview(int limit);

    /** 各类型与各观看状态的条目计数，适合渲染带数字的筛选标签。 */
    Mono<BangumiStatsVo> stats();

    /** 本地缓存是否已有任何条目（false 表示首次同步尚未完成或暂无数据）。 */
    Mono<Boolean> hasData();

    /** 本地存储是否可用（纯内存标记判断，不执行 IO）。 */
    boolean isAvailable();
}
