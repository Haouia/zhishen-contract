package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.nio.file.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static cn.zhishen.contracts.Values.*;

/** Write-ahead call and bill metadata. Never includes a prompt, response or credential. */
@Component
public class PilotModelJournal {
    static final String FORMAT="pilot-model-journal-v3",ZERO="0".repeat(64);
    static final String ANALYSIS_FORMAT="pilot-model-journal-v4";
    static final int MAX_BYTES=64*1024*1024,MAX_RECORDS=100000;
    static final Set<String> ENVELOPE=Set.of("format","client_id","instance_id","sequence","previous_sha256","recorded_at","type","payload");
    static final Set<String> DISPATCH=Set.of("attempt_id","request_id","contract_id","version_id","user_id","user_recovery_id","contract_recovery_id","attempt_no","invocation_id","provider","model","input_hash","prompt_version","policy_version","approval_reference","approval_sha256","usage_date","reserved_tokens","claimed_at","consented_at","queued_at","cost");
    static final Set<String> BILL=Set.of("attempt_id","invocation_id","actor_id","actor_recovery_id","reference","amount","reason_sha256","created_at");
    private final Db db;private final PilotSettings pilot;private final ObjectMapper mapper;private final String file;
    record State(long sequence,String sha256,Map<Long,String> prefixes,Map<String,JsonNode> claims,Map<String,JsonNode> dispatches,Map<String,JsonNode> bills){}
    public PilotModelJournal(Db db,PilotSettings pilot,ObjectMapper mapper,ModelSettings model,
            @Value("${app.pilot.model-journal:}")String file){
        this.db=db;this.pilot=pilot;this.file=file;
        this.mapper=mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        if(pilot.enabled()&&"http".equals(model.provider())&&(file.isBlank()||!Path.of(file).isAbsolute()||!Files.isDirectory(Path.of(file).getParent())))
            throw new IllegalArgumentException("APP_PILOT_MODEL_JOURNAL requires an absolute file in an existing controlled directory");
    }
    static void require(boolean value){if(!value)throw new IllegalArgumentException("Invalid model journal");}
    static void fields(JsonNode value,Set<String> expected){
        require(value!=null&&value.isObject());var names=new HashSet<String>();value.fieldNames().forEachRemaining(names::add);require(names.equals(expected));
    }
    static String string(JsonNode value,String field,int maximum){
        var node=value.path(field);require(node.isTextual());String text=node.asText();
        require(!text.isBlank()&&text.length()<=maximum&&text.chars().noneMatch(c->c<32));return text;
    }
    static long integer(JsonNode value,String field){var node=value.path(field);require(node.isIntegralNumber()&&node.canConvertToLong()&&node.longValue()>0);return node.longValue();}
    static String uuid(String text){require(UUID.fromString(text).toString().equals(text));return text;}
    static void digest(JsonNode value,String field){require(string(value,field,64).matches("[0-9a-f]{64}"));}
    static BigDecimal money(JsonNode value,String field,int scale){
        String text=string(value,field,40);require(text.matches("[0-9]{1,10}(?:\\.[0-9]{1,"+scale+"})?"));
        var amount=new BigDecimal(text);require(amount.compareTo(new BigDecimal("1000000"))<=0);return amount;
    }
    static void time(JsonNode value,String field){Instant.parse(string(value,field,40));}
    static String decimal(Object value){return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();}
    static String validate(String type,JsonNode value){
        if(Set.of("CLAIM","DISPATCH").contains(type)){
            var expectedFields=new HashSet<>(DISPATCH);if(value.has("task_kind")){expectedFields.add("task_kind");expectedFields.add("validation_budget");}fields(value,expectedFields);
            if(value.has("task_kind")){
                require("AI_ANALYSIS".equals(string(value,"task_kind",24))&&ReviewPromptFactory.ANALYSIS_VERSION.equals(value.path("prompt_version").asText()));
                var budget=value.path("validation_budget");if(!budget.isNull()){
                    fields(budget,Set.of("batch_id","policy_sha256","limit_cny","max_calls","pricing_reference"));
                    require(AiValidationPolicy.BATCH.equals(string(budget,"batch_id",80))&&"30".equals(string(budget,"limit_cny",20))&&integer(budget,"max_calls")==15&&!value.path("cost").isNull());digest(budget,"policy_sha256");string(budget,"pricing_reference",300);
                }
            }
            for(String name:List.of("attempt_id","request_id","contract_id","version_id","user_id","attempt_no","reserved_tokens"))integer(value,name);
            require(value.path("attempt_no").longValue()<=Integer.MAX_VALUE&&value.path("reserved_tokens").longValue()<=1000000000L);
            for(String name:List.of("user_recovery_id","contract_recovery_id","invocation_id"))uuid(string(value,name,36));
            require(Set.of("deepseek","http-compatible").contains(string(value,"provider",32)));
            string(value,"model",100);string(value,"prompt_version",50);string(value,"policy_version",50);
            require(string(value,"approval_reference",80).matches("[A-Za-z0-9][A-Za-z0-9_-]{5,79}"));
            digest(value,"input_hash");digest(value,"approval_sha256");time(value,"claimed_at");time(value,"consented_at");time(value,"queued_at");
            java.time.LocalDate.parse(string(value,"usage_date",10));
            var cost=value.path("cost");if(!cost.isNull()){
                fields(cost,Set.of("currency","input_price","output_price","reserved_amount"));require("CNY".equals(string(cost,"currency",3)));
                var input=money(cost,"input_price",6);var output=money(cost,"output_price",6);var reserved=money(cost,"reserved_amount",8);
                var expected=input.max(output).multiply(BigDecimal.valueOf(value.path("reserved_tokens").longValue())).divide(new BigDecimal("1000000"),8,RoundingMode.CEILING);
                require(expected.compareTo(reserved)==0&&input.max(output).signum()>0);
            }
            return value.path("invocation_id").asText();
        }
        require("BILL".equals(type));fields(value,BILL);integer(value,"attempt_id");integer(value,"actor_id");
        uuid(string(value,"invocation_id",36));uuid(string(value,"actor_recovery_id",36));
        require(string(value,"reference",100).matches("[A-Za-z0-9_.:/-]{1,100}"));money(value,"amount",8);digest(value,"reason_sha256");time(value,"created_at");
        return value.path("reference").asText();
    }
    State read(byte[] bytes,String instance)throws Exception{
        require(bytes.length<=MAX_BYTES);String body=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        require(body.isEmpty()||body.endsWith("\n"));String previous=ZERO;long sequence=0;
        var prefixes=new HashMap<Long,String>();prefixes.put(0L,ZERO);var claims=new LinkedHashMap<String,JsonNode>();var dispatches=new LinkedHashMap<String,JsonNode>();var bills=new LinkedHashMap<String,JsonNode>();
        var requestAttempts=new HashMap<String,String>();var subjects=new HashMap<Long,String>();var contracts=new HashMap<Long,String>();
        var identities=new HashMap<Long,String>();var billed=new HashSet<String>();
        String[] lines=body.split("\n",-1);
        for(int index=0;index<lines.length-1;index++){
            var row=mapper.readTree(lines[index]);fields(row,ENVELOPE);
            String format=string(row,"format",50);require(Set.of(FORMAT,ANALYSIS_FORMAT).contains(format)&&pilot.configuredClientId().equals(string(row,"client_id",40))&&instance.equals(string(row,"instance_id",36)));
            require(integer(row,"sequence")==sequence+1&&sequence<MAX_RECORDS&&previous.equals(string(row,"previous_sha256",64)));
            require(!Instant.parse(string(row,"recorded_at",40)).isAfter(Instant.now().plusSeconds(300)));
            String type=string(row,"type",10);var payload=row.path("payload");String key=validate(type,payload);
            require(ANALYSIS_FORMAT.equals(format)==payload.has("task_kind"));
            if("CLAIM".equals(type))AiValidationPolicy.checkLifetimeBudget(new State(sequence,previous,prefixes,claims,dispatches,bills),payload);
            var target="CLAIM".equals(type)?claims:"DISPATCH".equals(type)?dispatches:bills;require(target.putIfAbsent(key,payload)==null);
            String invocation=payload.path("invocation_id").asText();String identity=identities.putIfAbsent(integer(payload,"attempt_id"),invocation);require(identity==null||identity.equals(invocation));
            if(Set.of("CLAIM","DISPATCH").contains(type)){
                require(!billed.contains(invocation));
                String requestKey=payload.path("request_id").asText()+":"+payload.path("attempt_no").asText();String prior=requestAttempts.putIfAbsent(requestKey,invocation);require(prior==null||prior.equals(invocation));
                if("DISPATCH".equals(type))require(payload.equals(claims.get(key)));
                for(var pair:List.of(Map.entry(subjects,"user"),Map.entry(contracts,"contract"))){
                    long id=integer(payload,pair.getValue()+"_id");String subject=payload.path(pair.getValue()+"_recovery_id").asText();
                    String existing=pair.getKey().putIfAbsent(id,subject);require(existing==null||existing.equals(subject));
                }
            }else{
                require(billed.add(invocation));String subject=payload.path("actor_recovery_id").asText();
                String existing=subjects.putIfAbsent(integer(payload,"actor_id"),subject);require(existing==null||existing.equals(subject));
            }
            previous=sha(lines[index]);prefixes.put(++sequence,previous);
        }
        return new State(sequence,previous,prefixes,claims,dispatches,bills);
    }
    private JsonNode append(String type,JsonNode payload){
        try{
            payload=mapper.readTree(mapper.writeValueAsBytes(payload));
            String key=validate(type,payload);Path path=Path.of(file);require(path.isAbsolute()&&Files.isDirectory(path.getParent())&&!Files.isSymbolicLink(path));
            var marker=db.one("SELECT client_id,instance_id,recovery_state,model_journal_sequence,model_journal_sha256 FROM pilot_instance WHERE id=1 AND model_recovery_counters_ready=1 FOR UPDATE");
            require(marker!=null&&"ready".equals(marker.get("recovery_state"))&&pilot.configuredClientId().equals(marker.get("client_id")));
            String instance=uuid((String)marker.get("instance_id"));long checkpoint=num(marker.get("model_journal_sequence"));
            require(checkpoint==0||Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS));
            try(var channel=FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=channel.lock()){
                require(channel.size()<=MAX_BYTES);var bytes=ByteBuffer.allocate((int)channel.size());while(bytes.hasRemaining())require(channel.read(bytes)>=0);
                var state=read(bytes.array(),instance);require(Objects.equals(state.prefixes().get(checkpoint),marker.get("model_journal_sha256")));
                var existing=("CLAIM".equals(type)?state.claims():"DISPATCH".equals(type)?state.dispatches():state.bills()).get(key);long sequence=state.sequence();String hash=state.sha256();
                if(existing!=null){
                    var left=existing.deepCopy();var right=payload.deepCopy();if("BILL".equals(type)){((ObjectNode)left).remove("created_at");((ObjectNode)right).remove("created_at");}
                    require(left.equals(right));payload=existing;channel.force(true);
                }else{
                    if("CLAIM".equals(type))AiValidationPolicy.checkLifetimeBudget(state,payload);
                    require(sequence<MAX_RECORDS);var row=new LinkedHashMap<String,Object>();row.put("format",payload.has("task_kind")?ANALYSIS_FORMAT:FORMAT);row.put("client_id",pilot.configuredClientId());row.put("instance_id",instance);
                    row.put("sequence",++sequence);row.put("previous_sha256",hash);row.put("recorded_at",Instant.now().toString());row.put("type",type);row.put("payload",payload);
                    String line=mapper.writeValueAsString(row);byte[] encoded=(line+"\n").getBytes(StandardCharsets.UTF_8);require(channel.size()+encoded.length<=MAX_BYTES);
                    // Also reject identity conflicts before making this new intent durable.
                    byte[] combined=Arrays.copyOf(bytes.array(),bytes.capacity()+encoded.length);System.arraycopy(encoded,0,combined,bytes.capacity(),encoded.length);read(combined,instance);
                    var buffer=ByteBuffer.wrap(encoded);channel.position(channel.size());while(buffer.hasRemaining())channel.write(buffer);channel.force(true);hash=sha(line);
                }
                db.update("UPDATE pilot_instance SET model_journal_sequence=?,model_journal_sha256=? WHERE id=1",sequence,hash);return payload;
            }
        }catch(Exception error){if(error instanceof ApiException api&&Set.of("AI_VALIDATION_CAMPAIGN_CHANGED","AI_VALIDATION_BUDGET_EXHAUSTED").contains(api.code))throw api;throw new ApiException(503,"MODEL_JOURNAL_UNAVAILABLE","模型安全流水不可用，未确认本次操作，请管理员核对独立日志");}
    }
    public void claim(long attemptId){recordAttempt("CLAIM",attemptId);}
    public void dispatch(long attemptId){recordAttempt("DISPATCH",attemptId);}
    private void recordAttempt(String type,long attemptId){
        if(!pilot.enabled())return;
        var row=db.one("SELECT a.*,q.input_hash,q.prompt_version,q.policy_version,q.validation_budget,q.external_consent_at consented_at,q.queued_at,u.recovery_id user_identity,c.recovery_id contract_identity FROM review_attempts a JOIN review_requests q ON q.id=a.request_id JOIN users u ON u.id=a.user_id JOIN contracts c ON c.id=a.contract_id_snapshot WHERE a.id=?",attemptId);
        if(row==null||!"CLAIMED".equals(row.get("status"))||row.get("sent_at")!=null)throw new ApiException(409,"REVIEW_STATE_CHANGED","发送状态已变化");
        var payload=new LinkedHashMap<String,Object>();
        for(String name:List.of("request_id","user_id","attempt_no","invocation_id","provider","input_hash","prompt_version","policy_version","approval_reference","approval_sha256","usage_date","reserved_tokens","claimed_at","consented_at","queued_at"))payload.put(name,row.get(name));
        payload.put("attempt_id",attemptId);payload.put("contract_id",row.get("contract_id_snapshot"));payload.put("version_id",row.get("version_id_snapshot"));payload.put("model",row.get("model_name"));
        payload.put("user_recovery_id",row.get("user_identity"));payload.put("contract_recovery_id",row.get("contract_identity"));
        var cost=db.one("SELECT currency,input_price,output_price,reserved_amount FROM model_cost_ledger WHERE attempt_id=?",attemptId);
        if(cost!=null)for(String name:List.of("input_price","output_price","reserved_amount"))cost.put(name,decimal(cost.get(name)));payload.put("cost",cost);
        if("AI_ANALYSIS".equals(row.get("task_kind"))){payload.put("task_kind","AI_ANALYSIS");try{payload.put("validation_budget",row.get("validation_budget")==null?null:mapper.readTree((String)row.get("validation_budget")));}catch(Exception error){throw new ApiException(503,"AI_VALIDATION_POLICY_INVALID","验证政策快照无效");}}
        append(type,mapper.valueToTree(payload));
        db.update("UPDATE review_attempts SET user_recovery_id=?,contract_recovery_id=? WHERE id=?",row.get("user_identity"),row.get("contract_identity"),attemptId);
    }
    public Timestamp bill(long attemptId,Map<String,Object> actor,String reference,BigDecimal amount,String reason){
        if(!pilot.enabled())return Db.now();
        var attempt=db.one("SELECT invocation_id FROM review_attempts WHERE id=?",attemptId);
        if(attempt==null)throw new ApiException(409,"MODEL_ATTEMPT_MISSING","调用证据缺失，不能记录账单");
        var payload=new LinkedHashMap<String,Object>();payload.put("attempt_id",attemptId);payload.put("invocation_id",attempt.get("invocation_id"));
        payload.put("actor_id",actor.get("id"));payload.put("actor_recovery_id",actor.get("recovery_id"));payload.put("reference",reference);
        payload.put("amount",decimal(amount));payload.put("reason_sha256",sha(reason));payload.put("created_at",Db.now().toInstant().toString());
        return Timestamp.from(Instant.parse(append("BILL",mapper.valueToTree(payload)).path("created_at").asText()));
    }
}
