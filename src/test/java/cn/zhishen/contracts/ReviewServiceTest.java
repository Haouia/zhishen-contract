package cn.zhishen.contracts;

import org.junit.jupiter.api.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewServiceTest {
    private static ReviewService review;
    @BeforeAll static void setup() throws Exception {review=new ReviewService(new ObjectMapper());}
    @Test void allEightFixturesValidateInJava(){assertEquals(8,review.samples.size());for(String sid:review.samples.keySet()){var body=review.sampleContent(sid);assertEquals(5,review.output(body).path("checks").size());assertEquals(sid,review.fixture(body).path("sample_id").asText());}}
    @Test void unicodeWhitespaceMatchesContract(){assertEquals("a b c",review.normalize("\u3000 a\t b\u00a0c \u3000"));}
    @Test void unicodeScalarRejectsUnpairedSurrogate(){assertThrows(ApiException.class,()->review.normalize("\ud800"));}
    @Test void unicodeSupplementaryCharactersCountAsOne(){assertEquals(1,review.normalizeParagraphs(List.of("😀".repeat(6000))).size());}
    @Test void characterLimitIsEnforced(){assertThrows(ApiException.class,()->review.normalizeParagraphs(List.of("a".repeat(6001))));}
    @Test void paragraphLimitIsEnforced(){assertThrows(ApiException.class,()->review.normalizeParagraphs(Collections.nCopies(121,"a")));}
    @Test void emptyContentIsRejected(){assertThrows(ApiException.class,()->review.normalizeParagraphs(List.of("\t \n")));}
    @Test void unknownContentDoesNotProduceFakeReport(){var e=assertThrows(ApiException.class,()->review.output("未知虚构文本"));assertEquals("MOCK_SAMPLE_UNAVAILABLE",e.code);}
    @Test void missingChecksAreRejected(){assertThrows(ApiException.class,()->review.validate(new ObjectMapper().createObjectNode(),List.of("x")));}
    @Test void forgedEvidenceIsRejected(){var output=review.output(review.sampleContent("A")).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)output.path("checks").get(0)).put("evidence_text","并不存在的证据");assertThrows(ApiException.class,()->review.validate(output,Arrays.asList(review.sampleContent("A").split("\n"))));}
    @Test void duplicateRulesAreRejected(){var output=review.output(review.sampleContent("F")).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)output.path("checks").get(1)).put("rule_code",output.path("checks").get(0).path("rule_code").asText());assertThrows(ApiException.class,()->review.validate(output,Arrays.asList(review.sampleContent("F").split("\n"))));}
    @Test void passwordHashIsSaltedAndVerifiable(){String a=Values.password("Password2026!");String b=Values.password("Password2026!");assertNotEquals(a,b);assertTrue(Values.checkPassword("Password2026!",a));assertFalse(Values.checkPassword("incorrect",a));}
    @Test void integerIdsRejectBooleanAndFraction(){assertThrows(ApiException.class,()->Values.id(true));assertThrows(ApiException.class,()->Values.id(1.0));assertThrows(ApiException.class,()->Values.id(-1));}
}
