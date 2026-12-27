package top.roozen.bangumi.model;

import java.util.Locale;

public final class BangumiConverter {
    private BangumiConverter() {}

    public static Bangumi toBangumi(BilibiliApiResponse.BilibiliBangumiItem item, boolean useThumbnail, int typeNum) {
        Bangumi bangumi = new Bangumi();
        Bangumi.BangumiSpec spec = new Bangumi.BangumiSpec();
        spec.setId(item.getMediaId());
        spec.setTitle(item.getTitle());
        spec.setType(item.getSeasonTypeName());
        spec.setArea(extractFirstAreaName(item));
        spec.setCover(buildCoverUrl(item.getCover(), useThumbnail));
        spec.setTotalCount(buildTotalCountText(item.getTotalCount(), typeNum));
        spec.setDes(item.getEvaluate());
        spec.setUrl("https://www.bilibili.com/bangumi/media/md" + item.getMediaId());
        spec.setStatus(item.getFollowStatus() != null ? item.getFollowStatus() : 0);
        spec.setTypeNum(typeNum);
        parseStatData(item.getStat(), spec);
        if (item.getRating() != null) {
            spec.setScore(item.getRating().getScore());
        }
        bangumi.setSpec(spec);
        return bangumi;
    }

    private static String extractFirstAreaName(BilibiliApiResponse.BilibiliBangumiItem item) {
        if (item.getAreas() == null || item.getAreas().isEmpty() || item.getAreas().get(0) == null) {
            return null;
        }
        return item.getAreas().get(0).getName();
    }

    private static String buildCoverUrl(String coverUrl, boolean useThumbnail) {
        String httpsUrl = coverUrl == null ? "" : coverUrl.replaceFirst("^http://", "https://");
        return useThumbnail ? httpsUrl + "@220w_280h.webp" : httpsUrl;
    }

    private static String buildTotalCountText(int totalCount, int typeNum) {
        if (totalCount < 0) {
            return "-";
        }
        return String.format("全%d%s", totalCount, typeNum == 1 ? "话" : "集");
    }

    private static void parseStatData(BilibiliApiResponse.BilibiliBangumiItem.Stat stat, Bangumi.BangumiSpec spec) {
        if (stat == null) {
            spec.setFollow("-");
            spec.setView("-");
            spec.setDanmaku("-");
            spec.setCoin("-");
            return;
        }
        spec.setFollow(count(stat.getFollow()));
        spec.setView(count(stat.getView()));
        spec.setDanmaku(count(stat.getDanmaku()));
        spec.setCoin(count(stat.getCoin()));
    }

    private static String count(long num) {
        if (num < 0) return "-";
        if (num >= 100000000) return String.format(Locale.CHINA, "%.1f 亿", num / 100000000.0);
        if (num >= 10000) return String.format(Locale.CHINA, "%.1f 万", num / 10000.0);
        return String.valueOf(num);
    }
}
