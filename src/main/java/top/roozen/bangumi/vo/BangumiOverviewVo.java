package top.roozen.bangumi.vo;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 首页多小组件一次查询的聚合视图：同时提供追番与追剧预览及总量。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BangumiOverviewVo {
    private List<BangumiItemVo> anime;
    private List<BangumiItemVo> tv;
    private long animeTotal;
    private long tvTotal;
    private Long lastSyncAt;
    private boolean ready;
}
