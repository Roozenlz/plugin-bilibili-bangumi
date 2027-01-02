package top.roozen.bangumi.util;

/**
 * 分页 URL 拼接工具：供旧版 BangumiListResult 与新版 BangumiPageVo 共用。
 */
public final class BangumiPaginationUrlBuilder {

    private BangumiPaginationUrlBuilder() {}

    public static String buildPageUrl(int targetPage, int typeNum, int status, int size, boolean includeSize) {
        StringBuilder url = new StringBuilder("/bangumis/page/").append(targetPage)
            .append("?typeNum=").append(typeNum)
            .append("&status=").append(status);
        if (includeSize) {
            url.append("&size=").append(size);
        }
        return url.toString();
    }

    public static String buildPrevUrl(int page, int typeNum, int status, int size, boolean includeSize) {
        return page > 1 ? buildPageUrl(page - 1, typeNum, status, size, includeSize) : null;
    }

    public static String buildNextUrl(int page, int size, long total, int typeNum, int status, boolean includeSize) {
        return (long) page * size < total ? buildPageUrl(page + 1, typeNum, status, size, includeSize) : null;
    }
}
