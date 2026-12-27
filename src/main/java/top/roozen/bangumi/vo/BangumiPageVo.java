package top.roozen.bangumi.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
        return hasPrevious() ? pageUrl(page - 1) : null;
    }

    public String getNextUrl() {
        return hasNext() ? pageUrl(page + 1) : null;
    }

    private String pageUrl(int p) {
        return "/bangumis/page/" + p + "?typeNum=" + typeNum + "&status=" + status + "&size=" + size;
    }
}
