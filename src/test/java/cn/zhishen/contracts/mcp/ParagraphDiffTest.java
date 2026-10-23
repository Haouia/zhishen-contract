package cn.zhishen.contracts.mcp;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ParagraphDiffTest {
    @Test
    void reportsUnchangedRemovedAndAddedParagraphsWithBothSides() {
        var result = ParagraphDiff.compare(List.of("第一段", "旧条款", "末段"), List.of("第一段", "新条款", "末段"));

        assertEquals(2, result.unchanged());
        assertEquals(1, result.removed());
        assertEquals(1, result.added());
        assertEquals(List.of("unchanged", "removed", "added", "unchanged"),
                result.rows().stream().map(row -> String.valueOf(row.get("type"))).toList());
        assertEquals("旧条款", result.rows().get(1).get("base_text"));
        assertEquals("新条款", result.rows().get(2).get("target_text"));
    }
}
