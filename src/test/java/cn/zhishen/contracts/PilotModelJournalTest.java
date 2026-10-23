package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PilotModelJournalTest {
    @TempDir Path directory;
    final ObjectMapper mapper=new ObjectMapper();final Db db=mock(Db.class);
    final String instance=UUID.randomUUID().toString(),subject=UUID.randomUUID().toString(),contract=UUID.randomUUID().toString(),invocation=UUID.randomUUID().toString();
    final ModelSettings model=new ModelSettings("mock",null,null,null,false,false,null,null,0,0);
    PilotSettings pilot(){return new PilotSettings(true,"client-a",false,model,"技术服务",90,false);}
    PilotModelJournal journal(){return new PilotModelJournal(db,pilot(),mapper,model,directory.resolve("model.jsonl").toString());}
    Map<String,Object> dispatch(){
        var body=new LinkedHashMap<String,Object>();body.put("attempt_id",1L);body.put("request_id",1L);body.put("contract_id",1L);body.put("version_id",1L);body.put("user_id",1L);
        body.put("user_recovery_id",subject);body.put("contract_recovery_id",contract);body.put("attempt_no",1);body.put("invocation_id",invocation);body.put("provider","http-compatible");body.put("model","test-model");
        body.put("input_hash","a".repeat(64));body.put("prompt_version","contract-review-v1");body.put("policy_version","v4.0");body.put("approval_reference","DEMO-APPROVAL-001");body.put("approval_sha256","b".repeat(64));
        body.put("usage_date","2026-10-20");body.put("reserved_tokens",1000L);body.put("claimed_at",Instant.now().toString());
        body.put("consented_at",Instant.now().minusSeconds(1).toString());body.put("queued_at",Instant.now().minusSeconds(1).toString());
        body.put("cost",Map.of("currency","CNY","input_price","1","output_price","2","reserved_amount","0.002"));return body;
    }
    Map<String,Object> bill(){return new LinkedHashMap<>(Map.of("attempt_id",1L,"invocation_id",invocation,"actor_id",1L,"actor_recovery_id",subject,"reference","DEMO-BILL-001","amount","0.02","reason_sha256",Values.sha("虚构核对"),"created_at",Instant.now().toString()));}
    String line(String type,Map<String,Object> body,long sequence,String previous)throws Exception{
        return mapper.writeValueAsString(Map.of("format",body.containsKey("task_kind")?PilotModelJournal.ANALYSIS_FORMAT:PilotModelJournal.FORMAT,"client_id","client-a","instance_id",instance,"sequence",sequence,"previous_sha256",previous,"recorded_at",Instant.now().toString(),"type",type,"payload",body));
    }
    void source(long sequence,String hash){when(db.one("SELECT client_id,instance_id,recovery_state,model_journal_sequence,model_journal_sha256 FROM pilot_instance WHERE id=1 AND model_recovery_counters_ready=1 FOR UPDATE"))
            .thenReturn(Map.of("client_id","client-a","instance_id",instance,"recovery_state","ready","model_journal_sequence",sequence,"model_journal_sha256",hash));}
    @Test void analysisTaskAndLifetimeBudgetSurviveMixedProtocolRead()throws Exception{
        var legacy=dispatch();String first=line("CLAIM",legacy,1,PilotModelJournal.ZERO);var analysis=dispatch();analysis.put("attempt_id",2L);analysis.put("request_id",2L);analysis.put("invocation_id",UUID.randomUUID().toString());analysis.put("task_kind","AI_ANALYSIS");analysis.put("prompt_version",ReviewPromptFactory.ANALYSIS_VERSION);analysis.put("validation_budget",Map.of("batch_id",AiValidationPolicy.BATCH,"policy_sha256","c".repeat(64),"limit_cny","30","max_calls",15,"pricing_reference","DEMO-PRICE-001"));
        String second=line("CLAIM",analysis,2,Values.sha(first)),third=line("DISPATCH",analysis,3,Values.sha(second));var state=journal().read((first+"\n"+second+"\n"+third+"\n").getBytes(StandardCharsets.UTF_8),instance);
        assertEquals(2,state.claims().size());assertEquals("AI_ANALYSIS",state.dispatches().values().iterator().next().path("task_kind").asText());assertTrue(third.contains(PilotModelJournal.ANALYSIS_FORMAT));
        analysis.put("task_kind","OTHER");assertThrows(Exception.class,()->PilotModelJournal.validate("CLAIM",mapper.valueToTree(analysis)));
    }
    @Test void dispatchAndBillShareExactByteChainWithoutPromptOrReasonText()throws Exception{
        var attempt=dispatch();String first=line("CLAIM",attempt,1,PilotModelJournal.ZERO),second=line("DISPATCH",attempt,2,Values.sha(first)),third=line("BILL",bill(),3,Values.sha(second));
        var state=journal().read((first+"\n"+second+"\n"+third+"\n").getBytes(StandardCharsets.UTF_8),instance);
        assertEquals(3,state.sequence());assertEquals(Values.sha(third),state.sha256());assertEquals(1,state.claims().size());assertEquals(1,state.dispatches().size());assertEquals(1,state.bills().size());
        assertFalse(third.contains("虚构核对"));assertEquals(Values.sha(first),state.prefixes().get(1L));
    }
    @ParameterizedTest @CsvSource({"invocation_id,1","provider,mock","input_hash,invalid","approval_sha256,invalid","user_recovery_id,invalid","contract_recovery_id,invalid","approval_reference,?","usage_date,2026-13-01","claimed_at,invalid"})
    void rejectsInvalidDispatchIdentityScopeAndFields(String field,String invalid){var body=dispatch();body.put(field,invalid);assertThrows(Exception.class,()->PilotModelJournal.validate("DISPATCH",mapper.valueToTree(body)));}
    @Test void rejectsZeroFractionalAndExcessiveNumericMetadata(){
        for(Object bad:List.of(0L,-1L,1.5,1000000001L)){
            var body=dispatch();body.put("reserved_tokens",bad);assertThrows(Exception.class,()->PilotModelJournal.validate("DISPATCH",mapper.valueToTree(body)));
        }
        var body=dispatch();body.put("cost",Map.of("currency","CNY","input_price","1","output_price","2","reserved_amount","0"));assertThrows(Exception.class,()->PilotModelJournal.validate("DISPATCH",mapper.valueToTree(body)));
        body.put("cost",null);assertEquals(invocation,PilotModelJournal.validate("DISPATCH",mapper.valueToTree(body)));
    }
    @Test void rejectsUnknownDuplicatePartialAndInvalidUtf8Records()throws Exception{
        String valid=line("CLAIM",dispatch(),1,PilotModelJournal.ZERO);
        for(String text:List.of(valid,valid+"\n\n",valid.replace("\"format\":","\"extra\":0,\"format\":")+"\n",valid.replace("\"format\":","\"format\":\"duplicate\",\"format\":")+"\n"))
            assertThrows(Exception.class,()->journal().read(text.getBytes(StandardCharsets.UTF_8),instance));
        assertThrows(Exception.class,()->journal().read(new byte[]{(byte)0xff,10},instance));
    }
    @Test void rejectsReusedAttemptIdentityAndSecondBillForOneInvocation()throws Exception{
        String first=line("CLAIM",dispatch(),1,PilotModelJournal.ZERO);var second=dispatch();second.put("invocation_id",UUID.randomUUID().toString());second.put("attempt_no",2);
        String conflict=line("CLAIM",second,2,Values.sha(first));assertThrows(Exception.class,()->journal().read((first+"\n"+conflict+"\n").getBytes(StandardCharsets.UTF_8),instance));
        String one=line("BILL",bill(),1,PilotModelJournal.ZERO);var revised=bill();revised.put("reference","DEMO-BILL-002");String two=line("BILL",revised,2,Values.sha(one));
        assertThrows(Exception.class,()->journal().read((one+"\n"+two+"\n").getBytes(StandardCharsets.UTF_8),instance));
    }
    @Test void missingCommittedJournalCannotBeRecreated(){
        source(1,"a".repeat(64));when(db.one("SELECT invocation_id FROM review_attempts WHERE id=?",1L)).thenReturn(Map.of("invocation_id",invocation));
        var error=assertThrows(ApiException.class,()->journal().bill(1L,Map.of("id",1L,"recovery_id",subject),"DEMO-BILL-001",new BigDecimal("0.02"),"虚构核对"));
        assertEquals("MODEL_JOURNAL_UNAVAILABLE",error.code);assertFalse(Files.exists(directory.resolve("model.jsonl")));
    }
    @Test void billIntentIsDurableBeforeDatabaseCommitAndIdenticalRetryDoesNotDuplicate()throws Exception{
        source(0,PilotModelJournal.ZERO);when(db.one("SELECT invocation_id FROM review_attempts WHERE id=?",1L)).thenReturn(Map.of("invocation_id",invocation));
        doAnswer(call->{assertTrue(Files.size(directory.resolve("model.jsonl"))>0);return 1;}).when(db).update(eq("UPDATE pilot_instance SET model_journal_sequence=?,model_journal_sha256=? WHERE id=1"),anyLong(),anyString());
        var actor=Map.<String,Object>of("id",1L,"recovery_id",subject);var first=journal().bill(1L,actor,"DEMO-BILL-001",new BigDecimal("0.020"),"虚构核对");
        var second=journal().bill(1L,actor,"DEMO-BILL-001",new BigDecimal("0.02"),"虚构核对");assertEquals(first,second);
        assertEquals(1,journal().read(Files.readAllBytes(directory.resolve("model.jsonl")),instance).sequence());
        assertThrows(ApiException.class,()->journal().bill(1L,actor,"DEMO-BILL-001",new BigDecimal("0.03"),"虚构核对"));
    }
}
