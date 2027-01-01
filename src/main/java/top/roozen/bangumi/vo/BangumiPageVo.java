package top.roozen.bangumi.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import top.roozen.bangumi.util.BangumiPaginationUrlBuilder;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BangumiPageVo {
    private List<BangumiItemVo> items;
    private int page;
    private int size;
    private long total;
    private int typeNum;
    private int status;

    public int getTotalPages() {
        return size <= 0 ? 0 : (int) Math.ceil((double) total / size);
    }

    @JsonProperty("hasPrevious")
    public boolean hasPrevious() {
        return page > 1;
    }

    @JsonProperty("hasNext")
    public boolean hasNext() {
        return (long) page * size < total;
    }

    public String getPrevUrl() {
        return BangumiPaginationUrlBuilder.buildPrevUrl(page, typeNum, status, size, true);
    }

    public String getNextUrl() {
        return BangumiPaginationUrlBuilder.buildNextUrl(page, size, total, typeNum, status, true);
    }
}
