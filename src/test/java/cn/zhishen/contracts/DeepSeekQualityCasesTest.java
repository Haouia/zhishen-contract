package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DeepSeekQualityCasesTest {
    @Test void qualityDatasetIsSyntheticVersionedAndCoversFiveRiskPatterns() throws Exception {
        var mapper=new ObjectMapper();
        var root=mapper.readTree(Objects.requireNonNull(
                getClass().getResourceAsStream("/deepseek-quality-cases.json")));
        assertEquals("deepseek-quality-v1",root.path("version").asText());
        assertTrue(root.path("synthetic_only").asBoolean());
        assertEquals(5,root.path("cases").size());
        Set<String> ids=new HashSet<>(),focus=new HashSet<>();
        for(JsonNode item:root.path("cases")) {
            assertTrue(ids.add(item.path("id").asText()));
            assertFalse(item.path("purpose").asText().isBlank());
            assertTrue(item.path("content").isArray());
            String text=String.join("\n",mapper.convertValue(item.path("content"),String[].class));
            assertTrue(text.contains("虚构"));
            item.path("expected_focus").forEach(v->focus.add(v.asText()));
        }
        assertTrue(focus.containsAll(Set.of("PAYMENT_TIME","ACCEPTANCE","DELIVERY_SCOPE",
                "IP_OWNERSHIP","LIABILITY_LIMIT","PROMPT_BOUNDARY")));
    }
}
