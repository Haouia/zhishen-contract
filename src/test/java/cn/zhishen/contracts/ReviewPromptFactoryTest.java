package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReviewPromptFactoryTest {
    @Test
    void consentFingerprintDoesNotDependOnJacksonMapOrdering() throws Exception {
        var normal=new ReviewPromptFactory(new ObjectMapper());
        var sortedMapper=new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        var sorted=new ReviewPromptFactory(sortedMapper);

        assertEquals(normal.configurationFingerprint(),sorted.configurationFingerprint());
        assertEquals(64,normal.configurationFingerprint().length());
    }
}
