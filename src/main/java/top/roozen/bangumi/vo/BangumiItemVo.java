package top.roozen.bangumi.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 扁平化的番剧展示对象，不包含 Halo 扩展元数据，主题模板直接访问字段即可。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BangumiItemVo {
    /** B 站番剧 media_id */
    private String id;
    private String title;
    /** 类型名称（如 番剧、国创、电影等） */
    private String type;
    private String area;
    private String cover;
    private String totalCount;
    private String follow;
    private String view;
    private String danmaku;
    private String coin;
    private String score;
    private String des;
    private String url;
    /** 观看状态：1.想看 2.在看 3.已看 */
    private Integer status;
    /** 类型编号：1.追番 2.追剧 */
    private Integer typeNum;
    /** 后台填写的个人评分（可空） */
    private String myScore;
    /** 后台填写的个人短评（可空） */
    private String myRemark;
}
