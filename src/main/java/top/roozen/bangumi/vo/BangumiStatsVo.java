package top.roozen.bangumi.vo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 各类型与各观看状态的条目计数，适合渲染带数字的筛选标签。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BangumiStatsVo {
    private long animeTotal;
    private long tvTotal;
    private long animeWish;
    private long animeWatching;
    private long animeWatched;
    private long tvWish;
    private long tvWatching;
    private long tvWatched;
    private Long lastSyncAt;

    @JsonIgnore
    public long getTypeCount(int typeNum) {
        return typeNum == 2 ? tvTotal : animeTotal;
    }

    @JsonIgnore
    public long getStatusCount(int typeNum, int status) {
        if (status == 0) return getTypeCount(typeNum);
        if (typeNum == 2) {
            return switch (status) {
                case 1 -> tvWish;
                case 2 -> tvWatching;
                case 3 -> tvWatched;
                default -> 0L;
            };
        }
        return switch (status) {
            case 1 -> animeWish;
            case 2 -> animeWatching;
            case 3 -> animeWatched;
            default -> 0L;
        };
    }
}
