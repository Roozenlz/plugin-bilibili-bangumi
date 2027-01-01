package top.roozen.bangumi.model;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class BangumiConverterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static BilibiliApiResponse.BilibiliBangumiItem baseItem(String mediaId) {
        BilibiliApiResponse.BilibiliBangumiItem item = new BilibiliApiResponse.BilibiliBangumiItem();
        item.setMediaId(mediaId);
        item.setTitle("测试番剧");
        item.setSeasonTypeName("番剧");
        item.setFollowStatus(2);
        return item;
    }

    @Test
    void buildsTotalCountFromNewEpWhenTotalCountIsZeroOrNegative() {
        var ongoing = baseItem("100");
        ongoing.setTotalCount(0);
        var ep = new BilibiliApiResponse.BilibiliBangumiItem.NewEp();
        ep.setIndexShow("  更新至第115话  ");
        ongoing.setNewEp(ep);
        assertEquals("更新至第115话", BangumiConverter.toBangumi(ongoing, false, 1).getSpec().getTotalCount());

        var ongoingNoEp = baseItem("101");
        ongoingNoEp.setTotalCount(0);
        assertEquals("-", BangumiConverter.toBangumi(ongoingNoEp, false, 1).getSpec().getTotalCount());

        var ongoingBlankEp = baseItem("102");
        ongoingBlankEp.setTotalCount(0);
        var blankEp = new BilibiliApiResponse.BilibiliBangumiItem.NewEp();
        blankEp.setIndexShow("   ");
        ongoingBlankEp.setNewEp(blankEp);
        assertEquals("-", BangumiConverter.toBangumi(ongoingBlankEp, false, 1).getSpec().getTotalCount());

        var movie = baseItem("103");
        movie.setTotalCount(-1);
        assertEquals("-", BangumiConverter.toBangumi(movie, false, 1).getSpec().getTotalCount());

        var finishedAnime = baseItem("104");
        finishedAnime.setTotalCount(12);
        assertEquals("全12话", BangumiConverter.toBangumi(finishedAnime, false, 1).getSpec().getTotalCount());
        assertEquals("全12集", BangumiConverter.toBangumi(finishedAnime, false, 2).getSpec().getTotalCount());
    }

    @Test
    void handlesEmptyCoversAndAvoidsDuplicateThumbnailSuffix() {
        var nullCover = baseItem("200");
        nullCover.setCover(null);
        assertEquals("", BangumiConverter.toBangumi(nullCover, true, 1).getSpec().getCover());

        var blankCover = baseItem("201");
        blankCover.setCover("   ");
        assertEquals("", BangumiConverter.toBangumi(blankCover, true, 1).getSpec().getCover());

        var httpCover = baseItem("202");
        httpCover.setCover("http://i0.hdslb.com/a.jpg");
        assertEquals("https://i0.hdslb.com/a.jpg@220w_280h.webp",
            BangumiConverter.toBangumi(httpCover, true, 1).getSpec().getCover());
        assertEquals("https://i0.hdslb.com/a.jpg",
            BangumiConverter.toBangumi(httpCover, false, 1).getSpec().getCover());

        var alreadyProcessed = baseItem("203");
        alreadyProcessed.setCover("https://i0.hdslb.com/a.jpg@100w_100h.webp");
        assertEquals("https://i0.hdslb.com/a.jpg@100w_100h.webp",
            BangumiConverter.toBangumi(alreadyProcessed, true, 1).getSpec().getCover());
    }

    @Test
    void validatesUpstreamUrlDomainAndSchemeWithSafeFallback() {
        String fallback = "https://www.bilibili.com/bangumi/media/md300";

        var validSubdomain = baseItem("300");
        validSubdomain.setUrl("https://www.bilibili.com/bangumi/play/ss12345");
        assertEquals("https://www.bilibili.com/bangumi/play/ss12345",
            BangumiConverter.toBangumi(validSubdomain, false, 1).getSpec().getUrl());

        var validApexHttp = baseItem("300");
        validApexHttp.setUrl("http://bilibili.com/bangumi/play/ss12345");
        assertEquals("http://bilibili.com/bangumi/play/ss12345",
            BangumiConverter.toBangumi(validApexHttp, false, 1).getSpec().getUrl());

        for (String bad : new String[] {
            "",
            "   ",
            "javascript:alert(1)",
            "https://evilbilibili.com/bangumi/play/ss1",
            "https://bilibili.com.evil.com/bangumi/play/ss1",
            "https://user:pass@www.bilibili.com/bangumi/play/ss1",
            "https://www.bilibili.com@evil.com/bangumi/play/ss1",
            "//www.bilibili.com/bangumi/play/ss1",
            "ftp://www.bilibili.com/bangumi/play/ss1"
        }) {
            var item = baseItem("300");
            item.setUrl(bad);
            assertEquals(fallback, BangumiConverter.toBangumi(item, false, 1).getSpec().getUrl(),
                "非法 URL 应回退默认链接: " + bad);
        }
    }

    @Test
    void normalizesOutOfRangeFollowStatusAndParsesNewApiFields() throws Exception {
        for (Integer bad : new Integer[] {null, -1, 0, 4, 99}) {
            var item = baseItem("400");
            item.setFollowStatus(bad);
            assertEquals(BangumiConverter.DEFAULT_FOLLOW_STATUS, BangumiConverter.toBangumi(item, false, 1).getSpec().getStatus());
        }
        assertEquals(2, BangumiConverter.DEFAULT_FOLLOW_STATUS);
        assertEquals(1, BangumiConverter.normalizeFollowStatus(1));
        assertEquals(2, BangumiConverter.normalizeFollowStatus(2));
        assertEquals(3, BangumiConverter.normalizeFollowStatus(3));

        String json = """
            {"code":0,"message":"OK","data":{"total":1,"list":[{
              "media_id":"4313822","title":"连载测试","season_type_name":"番剧",
              "url":"https://www.bilibili.com/bangumi/play/ss42",
              "total_count":0,"formal_ep_count":115,"is_finish":0,"follow_status":2,
              "new_ep":{"id":999,"index_show":"更新至第115话"}
            }]}}
            """;
        BilibiliApiResponse parsed = mapper.readValue(json, BilibiliApiResponse.class);
        assertEquals(0, parsed.getCode());
        var parsedItem = parsed.getData().getList().get(0);
        assertEquals("https://www.bilibili.com/bangumi/play/ss42", parsedItem.getUrl());
        assertEquals(115, parsedItem.getFormalEpCount());
        assertEquals(0, parsedItem.getIsFinish());
        assertEquals("更新至第115话", parsedItem.getNewEp().getIndexShow());

        BilibiliApiResponse missingCode = mapper.readValue("{\"message\":\"bad\"}", BilibiliApiResponse.class);
        assertNull(missingCode.getCode(), "上游缺少 code 时必须解析为 null");
    }
}
