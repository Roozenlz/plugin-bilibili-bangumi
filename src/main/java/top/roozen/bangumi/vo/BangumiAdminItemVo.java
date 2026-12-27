package top.roozen.bangumi.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BangumiAdminItemVo {
    private String id;
    private Integer typeNum;
    private String title;
    private String type;
    private String area;
    private String cover;
    private String totalCount;
    private String score;
    private String follow;
    private String view;
    private Integer status;
    private String url;
    private String des;
    private String myScore;
    private String myRemark;
    private boolean hidden;
    private Long updatedAt;
}
