package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class AiAnalysisValidatorTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static final String CONTENT=String.join("\n","甲方：虚构甲公司。","乙方：虚构乙公司。","服务费用人民币10000元。","付款安排：甲方验收后支付10000元。","交付一份虚构测试报告。","验收由甲方书面确认。","履行期限：自双方确认日起至交付日止。");
    AiAnalysisValidator validator;
    @BeforeEach void setup()throws Exception{var normalizer=new ContractTextNormalizer(JSON);validator=new AiAnalysisValidator(new ReviewOutputValidator(JSON,normalizer),normalizer,JSON);}
    static ObjectNode output(){
        var output=JSON.createObjectNode();var facts=output.putArray("facts");String[] values={"虚构甲公司","虚构乙公司","人民币10000元","验收后",null,"一份虚构测试报告","甲方书面确认","自双方确认日起至交付日止"};int[] paragraphs={1,2,3,4,0,5,6,7};
        for(int i=0;i<8;i++){var fact=facts.addObject();fact.put("field",AiAnalysisValidator.FACTS.get(i));fact.put("status",values[i]==null?"MISSING":"PRESENT");fact.put("value",values[i]);var evidence=fact.putArray("evidence");if(values[i]!=null)evidence.addObject().put("paragraph_no",paragraphs[i]).put("quote",CONTENT.split("\n")[paragraphs[i]-1]);}
        var checks=output.putArray("checks");String[] codes={"PAYMENT_TIME","ACCEPTANCE","DELIVERY_SCOPE","IP_OWNERSHIP","LIABILITY_LIMIT"};
        for(int i=0;i<5;i++){var check=checks.addObject().put("rule_code",codes[i]).put("outcome",i==0?"RISK":i>2?"MISSING":"NO_ISSUE");check.put("risk_level",i==0||i>2?"MEDIUM":null);if(i==0)check.put("paragraph_no",4);else check.putNull("paragraph_no");check.put("evidence_text",i==0?"验收后支付10000元":null);check.put("reason","仅虚构开发标注，待人工核对。");check.put("suggestion",i==0||i>2?"请确认缺失条件。":null);}
        output.putArray("revisions").addObject().put("rule_code","PAYMENT_TIME").put("paragraph_no",4).put("original_text",CONTENT.split("\n")[3]).put("replacement_text","付款安排：甲方验收后［待确认：付款期限］支付10000元。").put("reason","补充待确认的付款期限，不猜测天数。");return output;
    }
    void invalid(ObjectNode output){assertThrows(ApiException.class,()->validator.validate(output,CONTENT));}
    @Test void completeAnalysisHasEightSourcedFactsFiveChecksAndBoundRevision(){assertEquals(8,validator.validate(output(),CONTENT).path("facts").size());}
    @Test void incompleteOrExtraSectionsAreRejected(){var value=output();value.remove("facts");invalid(value);value=output();value.put("other",true);invalid(value);}
    @Test void guessedFactOrWrongSourceCannotBeSaved(){var value=output();((ObjectNode)value.path("facts").get(2)).put("value","人民币20000元");invalid(value);value=output();((ObjectNode)value.path("facts").get(0).path("evidence").get(0)).put("paragraph_no",2);invalid(value);}
    @Test void missingAndAmbiguousFactsMustExposeUncertainty(){var value=output();((ObjectNode)value.path("facts").get(4)).put("value","30天");invalid(value);value=output();((ObjectNode)value.path("facts").get(4)).put("status","AMBIGUOUS");invalid(value);}
    @Test void duplicateFactsAndIncompleteFiveChecksAreRejected(){var value=output();((ObjectNode)value.path("facts").get(1)).put("field","party_a");invalid(value);value=output();((ArrayNode)value.path("checks")).remove(0);invalid(value);}
    @Test void changedAmountsCurrenciesAndInventedDeadlinesAreRejected(){for(String replacement:List.of("付款安排：甲方验收后支付20000元。","付款安排：甲方验收后支付10000美元。","付款安排：甲方验收后30天支付10000元。")){var value=output();((ObjectNode)value.path("revisions").get(0)).put("replacement_text",replacement);invalid(value);}}
    @Test void partialParagraphMissingRiskAndMultipleReplacementsAreRejected(){var value=output();((ObjectNode)value.path("revisions").get(0)).put("original_text","验收后支付10000元");invalid(value);value=output();((ObjectNode)value.path("revisions").get(0)).put("rule_code","IP_OWNERSHIP");invalid(value);value=output();((ArrayNode)value.path("revisions")).add(value.path("revisions").get(0).deepCopy());invalid(value);}
    @Test void replacementCannotInjectNewParagraph(){var value=output();((ObjectNode)value.path("revisions").get(0)).put("replacement_text","付款安排：甲方验收后支付10000元。\n其他内容");invalid(value);}
    @Test void twelveNewDevelopmentFixturesHaveValidSourceBoundExpectations()throws Exception{
        var file=java.nio.file.Path.of(Optional.ofNullable(System.getenv("ASSISTANT_DATASET_FILE")).orElse("evaluation/assistant-development-v1.json"));var cases=JSON.readTree(java.nio.file.Files.readAllBytes(file)).path("cases");assertEquals(12,cases.size());for(var sample:cases)assertNotNull(validator.validate(sample.path("expected"),sample.path("content").asText()),sample.path("case_id").asText());
    }
}
