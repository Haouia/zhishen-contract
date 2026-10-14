package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/** Manual paid/network acceptance test. Not selected by the normal Surefire *Test pattern. */
class DeepSeekLiveIT {
    @Test void deepSeekFlashReturnsValidatedContractReview() throws Exception {
        assertEquals("true",System.getenv("RUN_DEEPSEEK_LIVE_TEST"),
                "Set RUN_DEEPSEEK_LIVE_TEST=true to acknowledge one real external API call");
        String key=System.getenv("DEEPSEEK_API_KEY");
        assertNotNull(key,"DEEPSEEK_API_KEY must be configured locally");
        var mapper=new ObjectMapper();
        var settings=new ModelSettings("http",URI.create("https://api.deepseek.com/chat/completions"),
                key,"deepseek-flash",true,false,Duration.ofSeconds(5),Duration.ofSeconds(60),8192,131072);
        var provider=new HttpLlmReviewProvider(settings,new ReviewPromptFactory(mapper),mapper);
        String content=String.join("\n",
                "本合同仅为模型接口验收使用的虚构文本，不对应任何真实个人、企业或交易。",
                "乙方交付虚构网站源代码、部署说明和页面清单，交付范围以本段为准。",
                "甲方收到交付物后五个工作日内，按照页面清单逐项验收并书面反馈。",
                "验收通过后十个工作日内，甲方向乙方支付全部虚构合同价款。",
                "全部价款支付后，本项目新创作成果知识产权归甲方；乙方既有工具权利仍归乙方，并授予甲方项目内使用权。",
                "除故意或重大过失外，双方累计赔偿责任不超过本虚构合同总价。"
        );
        try {
            var result=provider.review(content);
            var validated=new ReviewOutputValidator(mapper,new ContractTextNormalizer(mapper))
                    .validate(result.output(), Arrays.asList(content.split("\\n")));
            assertEquals(5,validated.path("checks").size());
            assertFalse(result.modelName().isBlank());
            System.out.printf("DEEPSEEK_LIVE_OK model=%s promptTokens=%s completionTokens=%s totalTokens=%s%n",
                    result.modelName(),result.promptTokens(),result.completionTokens(),result.totalTokens());
        } finally { provider.close(); }
    }
}
