package top.roozen.bangumi.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BilibiliApiResponse {

    private Integer code;
    private String message;
    private int ttl;
    private DataNode data;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DataNode {
        private List<BilibiliBangumiItem> list;
        private int total;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BilibiliBangumiItem {
        private String title;
        @JsonProperty("season_type_name")
        private String seasonTypeName;
        private String cover;
        @JsonProperty("media_id")
        private String mediaId;
        @JsonProperty("total_count")
        private int totalCount;
        @JsonProperty("formal_ep_count")
        private Integer formalEpCount;
        @JsonProperty("is_finish")
        private Integer isFinish;
        @JsonProperty("follow_status")
        private Integer followStatus;
        private String url;
        @JsonProperty("new_ep")
        private NewEp newEp;
        private String evaluate;
        private List<Area> areas;
        private Stat stat;
        private Rating rating;

        @Data
        @JsonIgnoreProperties(ignoreUnknown = true)
        public static class NewEp {
            private Integer id;
            @JsonProperty("index_show")
            private String indexShow;
        }

        @Data
        @JsonIgnoreProperties(ignoreUnknown = true)
        public static class Area {
            private int id;
            private String name;
        }

        @Data
        @JsonIgnoreProperties(ignoreUnknown = true)
        public static class Stat {
            private long follow;
            private long view;
            private long danmaku;
            private long coin;
        }

        @Data
        @JsonIgnoreProperties(ignoreUnknown = true)
        public static class Rating {
            private String score;
        }
    }
}
