package top.roozen.bangumi.vo;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class BangumiVoJsonContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void serializesFlatFieldsAndPaginationWithoutExtensionWrapper() throws Exception {
        BangumiItemVo item = BangumiItemVo.builder()
            .id("4313822").title("测试番剧").score("9.8").status(2).typeNum(1).build();
        BangumiPageVo page = BangumiPageVo.builder()
            .items(List.of(item)).page(1).size(10).total(21).typeNum(1).status(0).build();

        JsonNode root = mapper.readTree(mapper.writeValueAsString(page));
        assertEquals(21, root.get("total").asInt());
        assertEquals(3, root.get("totalPages").asInt());
        assertFalse(root.get("hasPrevious").asBoolean());
        assertTrue(root.get("hasNext").asBoolean());
        assertTrue(root.get("nextUrl").asText().contains("/bangumis/page/2"));

        JsonNode first = root.get("items").get(0);
        assertEquals("测试番剧", first.get("title").asText());
        assertEquals("4313822", first.get("id").asText());
        assertNull(first.get("spec"), "新版 VO 不应有嵌套 spec 包装");
        assertNull(first.get("metadata"), "新版 VO 不应带 Halo metadata");
    }
}
