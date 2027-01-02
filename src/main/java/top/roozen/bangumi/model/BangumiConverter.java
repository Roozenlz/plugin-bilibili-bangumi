package top.roozen.bangumi.model;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

public final class BangumiConverter {
    public static final int DEFAULT_FOLLOW_STATUS = 2;

    private BangumiConverter() {}

    public static Bangumi toBangumi(BilibiliApiResponse.BilibiliBangumiItem item, boolean useThumbnail, int typeNum) {
        Bangumi bangumi = new Bangumi();
        Bangumi.BangumiSpec spec = new Bangumi.BangumiSpec();
        spec.setId(item.getMediaId());
        spec.setTitle(item.getTitle());
        spec.setType(item.getSeasonTypeName());
        spec.setArea(extractFirstAreaName(item));
        spec.setCover(buildCoverUrl(item.getCover(), useThumbnail));
        spec.setTotalCount(buildTotalCountText(item, typeNum));
        spec.setDes(item.getEvaluate());
        spec.setUrl(buildUrl(item.getUrl(), item.getMediaId()));
        spec.setStatus(normalizeFollowStatus(item.getFollowStatus()));
        spec.setTypeNum(typeNum);
        parseStatData(item.getStat(), spec);
        if (item.getRating() != null) {
            spec.setScore(item.getRating().getScore());
        }
        bangumi.setSpec(spec);
        return bangumi;
    }

    public static int normalizeFollowStatus(Integer followStatus) {
        if (followStatus != null && followStatus >= 1 && followStatus <= 3) {
            return followStatus;
        }
        return DEFAULT_FOLLOW_STATUS;
    }

    private static String extractFirstAreaName(BilibiliApiResponse.BilibiliBangumiItem item) {
        if (item.getAreas() == null || item.getAreas().isEmpty() || item.getAreas().get(0) == null) {
            return null;
        }
        return item.getAreas().get(0).getName();
    }

    private static String buildCoverUrl(String coverUrl, boolean useThumbnail) {
        if (coverUrl == null) {
            return "";
        }
        String trimmed = coverUrl.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String httpsUrl = trimmed.replaceFirst("(?i)^http://", "https://");
        if (!useThumbnail || httpsUrl.contains("@")) {
            return httpsUrl;
        }
        return httpsUrl + "@220w_280h.webp";
    }

    private static String buildTotalCountText(BilibiliApiResponse.BilibiliBangumiItem item, int typeNum) {
        int totalCount = item.getTotalCount();
        if (totalCount > 0) {
            return String.format("全%d%s", totalCount, typeNum == 1 ? "话" : "集");
        }
        if (item.getNewEp() != null && item.getNewEp().getIndexShow() != null) {
            String indexShow = item.getNewEp().getIndexShow().trim();
            if (!indexShow.isEmpty()) {
                return indexShow;
            }
        }
        return "-";
    }

    private static String buildUrl(String rawUrl, String mediaId) {
        String fallback = "https://www.bilibili.com/bangumi/media/md" + mediaId;
        if (rawUrl == null) {
            return fallback;
        }
        String candidate = rawUrl.trim();
        if (candidate.isEmpty()) {
            return fallback;
        }
        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                return fallback;
            }
            if (uri.getRawUserInfo() != null) {
                return fallback;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return fallback;
            }
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if (!"bilibili.com".equals(lowerHost) && !lowerHost.endsWith(".bilibili.com")) {
                return fallback;
            }
            return candidate;
        } catch (URISyntaxException e) {
            return fallback;
        }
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
