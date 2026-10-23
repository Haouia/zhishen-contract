package cn.zhishen.contracts;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DraftServiceTest {
    private final DraftService drafts=new DraftService();
    private final Map<String,Object> owner=Map.of("role","member");

    @Test void previewKeepsUnknownFactsVisible() {
        var result=drafts.generate(owner,Map.of("category","技术服务","party_a","虚构甲方","scope","虚构系统维护"));
        assertEquals(DraftService.TEMPLATE,result.get("template_id"));
        assertTrue(((String)result.get("content")).contains("委托方：虚构甲方"));
        assertTrue(((String)result.get("content")).contains("【待填写：费用及币种】"));
        assertTrue(((List<?>)result.get("missing")).contains("付款安排"));
        assertFalse(((String)result.get("content")).contains("DeepSeek"));
    }
    @Test void unsupportedTypeAndMalformedFieldsAreRejected() {
        assertThrows(ApiException.class,()->drafts.generate(owner,Map.of("category","其他")));
        assertThrows(ApiException.class,()->drafts.generate(owner,Map.of("category","技术服务","scope","第一行\n伪造条款")));
        assertThrows(ApiException.class,()->drafts.generate(owner,Map.of("category","技术服务","scope","第一行\u2028伪造条款")));
        assertThrows(ApiException.class,()->drafts.generate(owner,Map.of("category","技术服务","fee","x".repeat(301))));
        assertThrows(ApiException.class,()->drafts.generate(owner,Map.of("category","技术服务","fee",42)));
    }
    @Test void reviewerCannotGenerate() {
        var error=assertThrows(ApiException.class,()->drafts.generate(Map.of("role","reviewer"),Map.of("category","技术服务")));
        assertEquals(403,error.status);
    }
}
