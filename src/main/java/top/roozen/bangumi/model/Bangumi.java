package top.roozen.bangumi.model;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;

@Data
@EqualsAndHashCode(callSuper = true)
@GVK(group = "bangumi.roozen.top", version = "v1alpha1",
    kind = "Bangumi", singular = "bangumi", plural = "bangumis")
public class Bangumi extends AbstractExtension {
    @Schema(requiredMode = REQUIRED)
    private BangumiSpec spec;

    @Data
    public static class BangumiSpec {
        private String title;
        private String type;
        private String area;
        private String cover;
        private String totalCount;
        private String id;
        private String follow;
        private String view;
        private String danmaku;
        private String coin;
        private String score;
        private String des;
        private String url;
        /** 观看状态：1.想看 2.在看 3.已看（用于主题侧精确筛选）。 */
        private Integer status;
        /** 类型编号：1.追番 2.追剧。 */
        private Integer typeNum;
        /** 用户在后台填写的个人评分（本地持久化，同步不覆盖）。 */
        private String myScore;
        /** 用户在后台填写的个人短评（本地持久化，同步不覆盖）。 */
        private String myRemark;
    }
}
