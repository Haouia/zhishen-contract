package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static cn.zhishen.contracts.Values.*;

/** Offline recovery entry point. No Spring application context or HTTP server is started. */
public final class ModelRecoveryTool {
    static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final class Failure extends RuntimeException {final String code;Failure(String code){this.code=code;}}
    static void check(boolean value,String code){if(!value)throw new Failure(code);}
    static String text(JsonNode value,String name){var field=value.path(name);check(field.isTextual()&&!field.asText().isBlank(),"RECOVERY_CONFIGURATION_INVALID");return field.asText();}
    static String uuid(String value){try{check(UUID.fromString(value).toString().equals(value),"RECOVERY_IDENTITY_INVALID");return value;}catch(IllegalArgumentException error){throw new Failure("RECOVERY_IDENTITY_INVALID");}}
    static boolean flag(Object value){return Boolean.TRUE.equals(value)||value instanceof Number n&&n.longValue()==1;}
    static String fileHash(Path file)throws Exception{
        var hash=MessageDigest.getInstance("SHA-256");try(var in=Files.newInputStream(file)){byte[] bytes=new byte[65536];for(int size;(size=in.read(bytes))>=0;)hash.update(bytes,0,size);}return HexFormat.of().formatHex(hash.digest());
    }
    static byte[] approvedFile(String file,String digest)throws Exception{
        Path path=Path.of(file);check(path.isAbsolute()&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&Files.size(path)<=PilotModelJournal.MAX_BYTES,"RECOVERY_JOURNAL_MISSING_OR_INVALID");
        check(digest.matches("[0-9a-f]{64}"),"RECOVERY_CHECKPOINT_DIGEST_INVALID");byte[] bytes=Files.readAllBytes(path);
        check(PilotDeletionJournal.hash(bytes).equals(digest),"RECOVERY_CHECKPOINT_DIGEST_MISMATCH");return bytes;
    }
    static Instant timestamp(String value){try{check(value.matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d+)?Z"),"RECOVERY_CHECKPOINT_TIME_INVALID");return Instant.parse(value);}catch(java.time.DateTimeException error){throw new Failure("RECOVERY_CHECKPOINT_TIME_INVALID");}}
    static void fresh(String value,Instant minimum){Instant time=timestamp(value);check(!time.isBefore(minimum)&&!time.isAfter(Instant.now().plusSeconds(300)),"RECOVERY_CHECKPOINT_STALE");}
    static Timestamp time(JsonNode payload,String name){return Timestamp.from(Instant.parse(payload.path(name).asText()));}
    static Map<String,String> arguments(String[] args){
        var values=new HashMap<String,String>();var names=Set.of("--configuration","--artifact","--model-journal","--model-sha","--model-at","--deletion-journal","--deletion-sha","--deletion-at","--minimum","--reference","--security","--diagnostic");
        check(args.length%2==0,"RECOVERY_ARGUMENTS_INVALID");for(int i=0;i<args.length;i+=2)check(names.contains(args[i])&&!args[i+1].isBlank()&&values.putIfAbsent(args[i],args[i+1])==null,"RECOVERY_ARGUMENTS_INVALID");
        for(String name:names)if(!Set.of("--security","--diagnostic").contains(name))check(values.containsKey(name),"RECOVERY_ARGUMENTS_INVALID");return values;
    }
    public static void main(String[] args){
        Map<String,String> parsed=Map.of();
        try{parsed=arguments(args);System.out.println(JSON.writeValueAsString(run(parsed)));}
        catch(Failure error){diagnostic(parsed,error);System.err.println("MODEL_RECOVERY_FAILED: "+error.code);System.exit(2);}
        catch(Exception error){diagnostic(parsed,error);System.err.println("MODEL_RECOVERY_FAILED: "+error.getClass().getSimpleName());System.exit(2);}
    }
    static void diagnostic(Map<String,String> args,Exception error){
        if(!args.containsKey("--diagnostic"))return;
        try(var out=new java.io.PrintWriter(Files.newBufferedWriter(Path.of(args.get("--diagnostic")),java.nio.charset.StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE))){error.printStackTrace(out);}catch(Exception ignored){}
    }
    static Map<String,Object> run(Map<String,String> args)throws Exception{
        var config=JSON.readTree(Files.readAllBytes(Path.of(args.get("--configuration"))));
        check(config.path("expected_schema_version").isInt()&&config.path("expected_schema_version").intValue()==19,"RECOVERY_SCHEMA_UNSUPPORTED");
        String environment=text(config,"environment"),client=text(config,"client_id"),instance=uuid(text(config,"pilot_instance_id")),reference=args.get("--reference");
        check(Set.of("synthetic-test","production").contains(environment)&&client.matches("[a-z0-9][a-z0-9_-]{2,39}")&&reference.matches("[A-Za-z0-9][A-Za-z0-9_-]{5,79}"),"RECOVERY_CONFIGURATION_INVALID");
        Path artifact=Path.of(args.get("--artifact")).toRealPath();String artifactDigest=fileHash(artifact);check(artifact.equals(Path.of(text(config,"candidate_jar")).toRealPath())&&artifactDigest.equals(text(config,"candidate_sha256")),"RECOVERY_ARTIFACT_MISMATCH");
        Instant minimum=timestamp(args.get("--minimum"));fresh(args.get("--model-at"),minimum);fresh(args.get("--deletion-at"),minimum);
        var model=new ModelSettings("mock",null,null,null,false,false,null,null,0,0);var pilot=new PilotSettings(true,client,false,model,"技术服务",90,false);
        var calls=new PilotModelJournal(null,pilot,JSON,model,"").read(approvedFile(args.get("--model-journal"),args.get("--model-sha")),instance);
        var deletes=new PilotDeletionJournal(null,pilot,JSON,"").read(approvedFile(args.get("--deletion-journal"),args.get("--deletion-sha")),client,instance);
        Set<Long> allowed=null;
        if(args.containsKey("--security")){
            var state=JSON.readTree(Files.readAllBytes(Path.of(args.get("--security"))));
            PilotModelJournal.fields(state,Set.of("format","client_id","instance_id","captured_at","contract_ids"));
            check("pilot-recovery-allowlist-v1".equals(text(state,"format"))&&client.equals(text(state,"client_id"))&&instance.equals(text(state,"instance_id")),"RECOVERY_SECURITY_SCOPE_INVALID");
            fresh(text(state,"captured_at"),minimum);check(state.path("contract_ids").isArray()&&state.path("contract_ids").size()<=100000,"RECOVERY_SECURITY_SCOPE_INVALID");allowed=new HashSet<>();
            for(var id:state.path("contract_ids")){check(id.isIntegralNumber()&&id.canConvertToLong()&&id.longValue()>0,"RECOVERY_SECURITY_SCOPE_INVALID");allowed.add(id.longValue());}
        }
        var target=config.path("restore");String host=text(target,"host"),database=text(target,"database"),server=uuid(text(target,"server_uuid"));int port=target.path("port").asInt();
        check(Set.of("127.0.0.1","localhost").contains(host)&&port>0&&port<=65535&&database.matches("zhishen_restore_[a-z0-9_]{1,40}")&&!server.equals(uuid(text(config.path("source"),"server_uuid"))),"RECOVERY_DATABASE_SCOPE_INVALID");
        String user=System.getenv("RESTORE_DB_USER"),password=System.getenv("RESTORE_DB_PASSWORD");
        check(user!=null&&!user.isBlank()&&(!"production".equals(environment)||password!=null&&!password.isBlank()),"RECOVERY_CREDENTIALS_MISSING");
        String url="jdbc:mysql://"+host+":"+port+"/"+database+"?useUnicode=true&characterEncoding=UTF-8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true";
        try(var connection=DriverManager.getConnection(url,user,password==null?"":password)){
            var db=new Db(new JdbcTemplate(new SingleConnectionDataSource(connection,true)));var identity=db.one("SELECT @@server_uuid server_uuid,@@port port");
            check(server.equals(identity.get("server_uuid"))&&num(identity.get("port"))==port,"RECOVERY_DATABASE_IDENTITY_INVALID");
            check(db.count("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0")==0&&db.count("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1")==19,"RECOVERY_SCHEMA_MISMATCH");
            String lock="zhishen-recovery-"+instance;check(num(db.one("SELECT GET_LOCK(?,0) acquired",lock).get("acquired"))==1,"RECOVERY_BUSY");
            try{
                var result=new ModelRecoveryTool(db,connection,client,instance,reference,args.get("--model-sha"),artifactDigest,calls,deletes,allowed).reconcile(database,environment);
                result.put("deletion_journal_sha256",args.get("--deletion-sha"));return result;
            }
            finally{try{connection.rollback();}catch(SQLException ignored){}db.one("SELECT RELEASE_LOCK(?) released",lock);}
        }
    }
    private final Db db;private final Connection connection;private final String client,instance,reference,digest,artifactDigest;
    private final PilotModelJournal.State calls;private final PilotDeletionJournal.State deletes;private final Set<Long> allowed;
    ModelRecoveryTool(Db db,Connection connection,String client,String instance,String reference,String digest,String artifactDigest,PilotModelJournal.State calls,PilotDeletionJournal.State deletes,Set<Long> allowed){
        this.db=db;this.connection=connection;this.client=client;this.instance=instance;this.reference=reference;this.digest=digest;this.artifactDigest=artifactDigest;this.calls=calls;this.deletes=deletes;this.allowed=allowed;
    }
    Map<String,Object> reconcile(String database,String environment)throws Exception{
        connection.setAutoCommit(false);var marker=db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE");
        check(marker!=null&&client.equals(marker.get("client_id"))&&instance.equals(marker.get("instance_id")),"RECOVERY_PILOT_IDENTITY_INVALID");
        boolean prior="reconciled".equals(marker.get("recovery_state"));
        if(prior){
            check(reference.equals(marker.get("recovery_reference"))&&digest.equals(marker.get("model_recovery_file_sha256"))&&deletes.sequence()==num(marker.get("deletion_sequence"))&&deletes.sha256().equals(marker.get("deletion_sha256")),"RECOVERY_ALREADY_RECONCILED_WITH_DIFFERENT_APPROVAL");
            var binding=db.one("SELECT target FROM audit WHERE action='Recovery model artifact binding' ORDER BY id DESC LIMIT 1");
            check(binding!=null&&artifactDigest.equals(binding.get("target")),"RECOVERY_ARTIFACT_BINDING_MISMATCH");
        }
        else check("required".equals(marker.get("recovery_state")),"RECOVERY_NOT_QUARANTINED");
        check(Objects.equals(calls.prefixes().get(num(marker.get("model_journal_sequence"))),marker.get("model_journal_sha256")),"RECOVERY_MODEL_JOURNAL_FORK");
        check(Objects.equals(deletes.prefixes().get(num(marker.get("deletion_sequence"))),marker.get("deletion_sha256")),"RECOVERY_DELETION_JOURNAL_FORK");
        long before=db.count("SELECT COUNT(*) FROM contracts"),imported=0;
        if(!prior){
            validateUsage();validateRequestHistory();validateReports();
            for(var payload:calls.claims().values())if(mergeAttempt(payload))imported++;
            normalizeActiveAttempts();synchronizeRequests();
            for(var payload:calls.bills().values())mergeBill(payload);
            validateUsage();validateCosts();
            for(var contract:db.all("SELECT id,recovery_id FROM contracts"))if(deletes.deleted().contains(contract.get("recovery_id"))||allowed!=null&&!allowed.contains(num(contract.get("id"))))db.update("DELETE FROM contracts WHERE id=?",contract.get("id"));
            db.update("DELETE FROM sessions");
            db.update("UPDATE users SET active=0,credential_reset_required=1,password=?",Values.password(UUID.randomUUID().toString()+UUID.randomUUID()));
            db.update("UPDATE user_invitations SET revoked_at=UTC_TIMESTAMP() WHERE consumed_at IS NULL AND revoked_at IS NULL");
            db.update("UPDATE contract_members SET active=0,revoked_by=NULL,revoked_at=UTC_TIMESTAMP() WHERE active=1");
            db.update("UPDATE contracts SET status='draft',updated_at=UTC_TIMESTAMP() WHERE status='in_review'");
            db.update("UPDATE tasks SET status='cancelled',decision=?,completed_at=UTC_TIMESTAMP() WHERE status='pending'","Recovery quarantine: "+reference);
            db.update("DELETE FROM review_worker_health");
            db.update("UPDATE pilot_instance SET recovery_state='reconciled',recovery_reference=?,reconciled_at=UTC_TIMESTAMP(),deletion_sequence=?,deletion_sha256=?,model_journal_sequence=?,model_journal_sha256=?,model_recovery_file_sha256=?,model_recovery_counters_ready=FALSE WHERE id=1",reference,deletes.sequence(),deletes.sha256(),calls.sequence(),calls.sha256(),digest);
            db.update("INSERT INTO audit(user_id,action,target,created_at) VALUES(NULL,'Recovery security reconciliation',?,UTC_TIMESTAMP())",reference);
            db.update("INSERT INTO audit(user_id,action,target,created_at) VALUES(NULL,'Recovery model artifact binding',?,UTC_TIMESTAMP())",artifactDigest);
        }
        if(prior){validateUsage();validateRequestHistory();validateReports();validateCosts();}
        long after=db.count("SELECT COUNT(*) FROM contracts");var floors=identifierFloors();connection.commit();connection.setAutoCommit(true);
        if(!prior||!flag(marker.get("model_recovery_counters_ready"))){
            for(var floor:floors.entrySet())db.update("ALTER TABLE "+floor.getKey()+" AUTO_INCREMENT="+floor.getValue());
            db.update("UPDATE pilot_instance SET model_recovery_counters_ready=TRUE WHERE id=1 AND recovery_state='reconciled' AND recovery_reference=? AND model_recovery_file_sha256=?",reference,digest);
        }
        var result=new LinkedHashMap<String,Object>();result.put("mode","Reconcile");result.put("environment",environment);result.put("database",database);result.put("recovery_state","reconciled");result.put("recovery_reference",reference);
        result.put("removed_contracts",before-after);result.put("imported_attempts",imported);result.put("deletion_sequence",deletes.sequence());result.put("model_sequence",calls.sequence());result.put("model_journal_sha256",digest);result.put("artifact_sha256",artifactDigest);result.put("already_reconciled",prior);result.put("resumed_counters",prior&&!flag(marker.get("model_recovery_counters_ready")));result.put("model_recovery_counters_ready",true);result.put("identifier_floors",floors);return result;
    }
    void validateRequestHistory(){
        for(var request:db.all("SELECT id,provider,status,attempt_count FROM review_requests WHERE provider<>'mock'")){
            check(Set.of("http-compatible","deepseek").contains(request.get("provider")),"MODEL_RECOVERY_REQUEST_PROVIDER_INVALID");
            if(Set.of("RUNNING","UNCERTAIN","SUCCEEDED").contains(request.get("status")))
                check(db.count("SELECT COUNT(*) FROM review_attempts WHERE request_id=? AND attempt_no=?",request.get("id"),request.get("attempt_count"))==1,"MODEL_RECOVERY_ATTEMPT_EVIDENCE_MISSING");
        }
    }
    void validateUsage(){
        check(db.count("SELECT COUNT(*) FROM review_attempts WHERE reserved_tokens<0 OR prompt_tokens<0 OR completion_tokens<0 OR total_tokens<0")==0,"MODEL_RECOVERY_USAGE_INVALID");
        check(db.count("SELECT COUNT(*) FROM review_attempts WHERE (status IN ('CLAIMED','SENT') AND budget_settled=TRUE) OR (status NOT IN ('CLAIMED','SENT') AND budget_settled=FALSE)")==0,"MODEL_RECOVERY_ATTEMPT_BUDGET_CONFLICT");
        for(var row:db.all("SELECT * FROM model_daily_usage")){
            long uid=num(row.get("user_id"));Object day=row.get("usage_date");
            for(String field:List.of("attempts","reserved_tokens","consumed_tokens","uncertain_tokens"))check(num(row.get(field))>=0,"MODEL_RECOVERY_USAGE_INVALID");
            check(num(row.get("attempts"))==db.count("SELECT COUNT(*) FROM review_attempts WHERE user_id=? AND usage_date=? AND provider<>'mock'",uid,day),"MODEL_RECOVERY_USAGE_EVIDENCE_MISSING");
            long reserved=db.count("SELECT COALESCE(SUM(reserved_tokens),0) FROM review_attempts WHERE user_id=? AND usage_date=? AND budget_settled=FALSE AND provider<>'mock'",uid,day);
            check(reserved==num(row.get("reserved_tokens")),"MODEL_RECOVERY_RESERVATION_MISMATCH");
            long consumed=db.count("SELECT COALESCE(SUM(total_tokens),0) FROM review_attempts WHERE user_id=? AND usage_date=? AND budget_settled=TRUE AND total_tokens IS NOT NULL AND provider<>'mock'",uid,day);
            long unknown=db.count("SELECT COALESCE(SUM(reserved_tokens),0) FROM review_attempts WHERE user_id=? AND usage_date=? AND budget_settled=TRUE AND total_tokens IS NULL AND provider<>'mock'",uid,day);
            check(consumed==num(row.get("consumed_tokens"))&&unknown==num(row.get("uncertain_tokens")),"MODEL_RECOVERY_TOKEN_HISTORY_MISMATCH");
            var account=db.one("SELECT recovery_id FROM users WHERE id=?",uid);check(account==null||row.get("user_recovery_id")==null||Objects.equals(account.get("recovery_id"),row.get("user_recovery_id")),"MODEL_RECOVERY_SUBJECT_CONFLICT");
        }
        check(db.count("SELECT COUNT(*) FROM review_attempts a LEFT JOIN model_daily_usage m ON m.user_id=a.user_id AND m.usage_date=a.usage_date WHERE a.provider<>'mock' AND m.user_id IS NULL")==0,"MODEL_RECOVERY_USAGE_EVIDENCE_MISSING");
    }
    void validateReports()throws Exception{
        var normalizer=new ContractTextNormalizer(JSON);var validator=new ReviewOutputValidator(JSON,normalizer);
        for(var request:db.all("SELECT * FROM review_requests WHERE status='SUCCEEDED'")){
            if("AI_ANALYSIS".equals(request.get("task_kind"))){validateAnalysis(request,normalizer,validator);continue;}
            var report=db.one("SELECT * FROM reports WHERE id=? AND version_id=?",request.get("report_id"),request.get("version_id"));var version=db.one("SELECT content FROM versions WHERE id=?",request.get("version_id"));
            check(report!=null&&version!=null&&"VALIDATED".equals(report.get("validation_status")),"MODEL_RECOVERY_REPORT_EVIDENCE_MISSING");
            check("http".equals(report.get("mode"))&&Objects.equals(report.get("contract_id"),request.get("contract_id"))&&Objects.equals(report.get("provider"),request.get("provider"))&&Objects.equals(report.get("prompt_version"),request.get("prompt_version"))&&Objects.equals(report.get("policy_version"),request.get("policy_version"))&&request.get("approval_reference")!=null&&Objects.equals(report.get("approval_reference"),request.get("approval_reference"))&&Objects.equals(report.get("approval_sha256"),request.get("approval_sha256")),"MODEL_RECOVERY_REPORT_PROVENANCE_MISMATCH");
            String body=String.join("\n",normalizer.normalizeParagraphs(Arrays.asList(((String)version.get("content")).split("\n"))));
            check(sha(body).equals(request.get("input_hash"))&&Objects.equals(report.get("input_hash"),request.get("input_hash")),"MODEL_RECOVERY_REPORT_INPUT_MISMATCH");
            validator.validate(JSON.readTree((String)report.get("output")),Arrays.asList(body.split("\n")));
        }
    }
    void validateAnalysis(Map<String,Object> request,ContractTextNormalizer normalizer,ReviewOutputValidator validator)throws Exception{
        var analysis=db.one("SELECT * FROM contract_ai_analyses WHERE request_id=?",request.get("id"));var version=db.one("SELECT content FROM versions WHERE id=? AND contract_id=?",request.get("version_id"),request.get("contract_id"));
        check(analysis!=null&&version!=null&&"PARTY_B".equals(analysis.get("review_side"))&&ReviewPromptFactory.ANALYSIS_VERSION.equals(request.get("prompt_version"))&&request.get("approval_reference")!=null&&request.get("report_id")==null,"MODEL_RECOVERY_ANALYSIS_EVIDENCE_MISSING");
        String content=(String)version.get("content");check(sha(content).equals(request.get("input_hash"))&&Objects.equals(analysis.get("input_hash"),request.get("input_hash")),"MODEL_RECOVERY_ANALYSIS_INPUT_MISMATCH");
        var output=new AiAnalysisValidator(validator,normalizer,JSON).validate(JSON.readTree((String)analysis.get("output")),content);var candidates=db.all("SELECT * FROM ai_revision_candidates WHERE analysis_id=? ORDER BY paragraph_no",request.get("id"));
        check(candidates.size()==output.path("revisions").size(),"MODEL_RECOVERY_ANALYSIS_CANDIDATE_MISMATCH");
        for(var candidate:candidates){
            boolean matched=false;for(var revision:output.path("revisions"))if(num(candidate.get("paragraph_no"))==revision.path("paragraph_no").asLong()){
                matched=Objects.equals(candidate.get("rule_code"),revision.path("rule_code").asText())&&Objects.equals(candidate.get("original_text"),revision.path("original_text").asText())&&Objects.equals(candidate.get("replacement_text"),revision.path("replacement_text").asText())&&Objects.equals(candidate.get("reason"),revision.path("reason").asText());
            }check(matched,"MODEL_RECOVERY_ANALYSIS_CANDIDATE_MISMATCH");
            var decision=db.one("SELECT decision FROM ai_revision_reviews WHERE candidate_id=? ORDER BY id DESC LIMIT 1",candidate.get("id"));
            check(decision==null?"pending".equals(candidate.get("review_status")):Objects.equals(decision.get("decision"),candidate.get("review_status")),"MODEL_RECOVERY_ANALYSIS_REVIEW_MISMATCH");
        }
        var adoption=db.one("SELECT * FROM ai_revision_adoptions WHERE analysis_id=?",request.get("id"));if(adoption!=null){
            var ids=JSON.readTree((String)adoption.get("candidate_ids"));check(ids.isArray()&&!ids.isEmpty()&&ids.size()<=5,"MODEL_RECOVERY_ANALYSIS_ADOPTION_MISMATCH");var selected=new TreeSet<String>();for(var id:ids)check(id.isTextual()&&selected.add(id.asText()),"MODEL_RECOVERY_ANALYSIS_ADOPTION_MISMATCH");
            check(sha(request.get("input_hash")+"\n"+String.join("\n",selected)).equals(adoption.get("selection_sha256")),"MODEL_RECOVERY_ANALYSIS_ADOPTION_MISMATCH");var paragraphs=new ArrayList<>(Arrays.asList(content.split("\n")));
            for(String id:selected){var candidate=db.one("SELECT * FROM ai_revision_candidates WHERE id=? AND analysis_id=? AND review_status='accepted'",id,request.get("id"));check(candidate!=null,"MODEL_RECOVERY_ANALYSIS_ADOPTION_MISMATCH");paragraphs.set((int)num(candidate.get("paragraph_no"))-1,(String)candidate.get("replacement_text"));}
            var adopted=db.one("SELECT content FROM versions WHERE id=? AND contract_id=?",adoption.get("version_id"),request.get("contract_id"));check(adopted!=null&&String.join("\n",normalizer.normalizeParagraphs(paragraphs)).equals(adopted.get("content")),"MODEL_RECOVERY_ANALYSIS_ADOPTION_MISMATCH");
        }
    }
    static boolean sameAmount(Object left,Object right){return left==null?right==null:right!=null&&new BigDecimal(left.toString()).compareTo(new BigDecimal(right.toString()))==0;}
    boolean mergeAttempt(JsonNode payload){
        long aid=payload.path("attempt_id").asLong(),uid=payload.path("user_id").asLong();String invocation=payload.path("invocation_id").asText();
        boolean sent=calls.dispatches().containsKey(invocation);
        var account=db.one("SELECT recovery_id FROM users WHERE id=?",uid);check(account==null||payload.path("user_recovery_id").asText().equals(account.get("recovery_id")),"MODEL_RECOVERY_SUBJECT_CONFLICT");
        var contract=db.one("SELECT recovery_id FROM contracts WHERE id=?",payload.path("contract_id").asLong());check(contract==null||payload.path("contract_recovery_id").asText().equals(contract.get("recovery_id")),"MODEL_RECOVERY_CONTRACT_CONFLICT");
        var existing=db.one("SELECT * FROM review_attempts WHERE id=? OR invocation_id=?",aid,invocation);var cost=payload.path("cost");
        if(existing!=null){
            check(Objects.equals(existing.get("task_kind"),payload.path("task_kind").asText("REVIEW")),"MODEL_RECOVERY_TASK_KIND_CONFLICT");
            check(num(existing.get("id"))==aid&&invocation.equals(existing.get("invocation_id"))&&num(existing.get("user_id"))==uid&&num(existing.get("request_id"))==payload.path("request_id").asLong()&&num(existing.get("attempt_no"))==payload.path("attempt_no").asLong()&&num(existing.get("reserved_tokens"))==payload.path("reserved_tokens").asLong()&&Objects.equals(existing.get("usage_date"),payload.path("usage_date").asText()),"MODEL_RECOVERY_ATTEMPT_CONFLICT");
            check(num(existing.get("contract_id_snapshot"))==payload.path("contract_id").asLong()&&num(existing.get("version_id_snapshot"))==payload.path("version_id").asLong()&&Objects.equals(existing.get("provider"),payload.path("provider").asText())&&Objects.equals(existing.get("model_name"),payload.path("model").asText())&&Objects.equals(existing.get("approval_reference"),payload.path("approval_reference").asText())&&Objects.equals(existing.get("approval_sha256"),payload.path("approval_sha256").asText()),"MODEL_RECOVERY_ATTEMPT_CONFLICT");
            check(existing.get("user_recovery_id")==null||Objects.equals(existing.get("user_recovery_id"),payload.path("user_recovery_id").asText()),"MODEL_RECOVERY_SUBJECT_CONFLICT");
            check(existing.get("contract_recovery_id")==null||Objects.equals(existing.get("contract_recovery_id"),payload.path("contract_recovery_id").asText()),"MODEL_RECOVERY_CONTRACT_CONFLICT");
            var ledger=db.one("SELECT * FROM model_cost_ledger WHERE attempt_id=?",aid);check(cost.isNull()?ledger==null:ledger!=null&&num(ledger.get("user_id"))==uid&&Objects.equals(ledger.get("usage_date"),payload.path("usage_date").asText())&&Objects.equals(ledger.get("currency"),cost.path("currency").asText())&&sameAmount(ledger.get("input_price"),cost.path("input_price").asText())&&sameAmount(ledger.get("output_price"),cost.path("output_price").asText())&&sameAmount(ledger.get("reserved_amount"),cost.path("reserved_amount").asText()),"MODEL_RECOVERY_COST_CONFLICT");
            db.update("UPDATE review_attempts SET user_recovery_id=?,contract_recovery_id=? WHERE id=?",payload.path("user_recovery_id").asText(),payload.path("contract_recovery_id").asText(),aid);return false;
        }
        db.update("INSERT INTO review_attempts(id,request_id,contract_id_snapshot,version_id_snapshot,user_id,attempt_no,invocation_id,provider,model_name,worker_id,status,reserved_tokens,usage_date,budget_settled,claimed_at,finished_at,created_at,updated_at,user_recovery_id,contract_recovery_id,approval_reference,approval_sha256,error_code,prompt_tokens,completion_tokens,total_tokens) VALUES(?,?,?,?,?,?,?,?,?,'recovery',?,?,?,TRUE,?,UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP(),?,?,?,?,?,?,?,?)",aid,payload.path("request_id").asLong(),payload.path("contract_id").asLong(),payload.path("version_id").asLong(),uid,payload.path("attempt_no").asInt(),invocation,payload.path("provider").asText(),payload.path("model").asText(),sent?"UNCERTAIN":"FAILED",payload.path("reserved_tokens").asLong(),payload.path("usage_date").asText(),time(payload,"claimed_at"),payload.path("user_recovery_id").asText(),payload.path("contract_recovery_id").asText(),payload.path("approval_reference").asText(),payload.path("approval_sha256").asText(),sent?"RECOVERY_DISPATCH_INTENT":"RECOVERY_BEFORE_SEND",sent?null:0,sent?null:0,sent?null:0);
        db.update("UPDATE review_attempts SET task_kind=? WHERE id=?",payload.path("task_kind").asText("REVIEW"),aid);
        var usage=db.one("SELECT user_recovery_id FROM model_daily_usage WHERE user_id=? AND usage_date=?",uid,payload.path("usage_date").asText());
        check(usage==null||usage.get("user_recovery_id")==null||Objects.equals(usage.get("user_recovery_id"),payload.path("user_recovery_id").asText()),"MODEL_RECOVERY_SUBJECT_CONFLICT");
        db.update("INSERT INTO model_daily_usage(user_id,usage_date,attempts,uncertain_tokens,user_recovery_id) VALUES(?,?,1,?,?) ON DUPLICATE KEY UPDATE attempts=attempts+1,uncertain_tokens=uncertain_tokens+VALUES(uncertain_tokens),user_recovery_id=COALESCE(user_recovery_id,VALUES(user_recovery_id))",uid,payload.path("usage_date").asText(),sent?payload.path("reserved_tokens").asLong():0,payload.path("user_recovery_id").asText());
        if(!cost.isNull())db.update("INSERT INTO model_cost_ledger(attempt_id,user_id,usage_date,currency,input_price,output_price,reserved_amount,status,estimated_amount,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,UTC_TIMESTAMP(),UTC_TIMESTAMP())",aid,uid,payload.path("usage_date").asText(),cost.path("currency").asText(),cost.path("input_price").asText(),cost.path("output_price").asText(),cost.path("reserved_amount").asText(),sent?"UNRESOLVED":"ESTIMATED",sent?null:BigDecimal.ZERO);return true;
    }
    void normalizeActiveAttempts(){
        for(var attempt:db.all("SELECT * FROM review_attempts WHERE status IN ('CLAIMED','SENT')")){
            check(!flag(attempt.get("budget_settled")),"MODEL_RECOVERY_ATTEMPT_BUDGET_CONFLICT");
            check(!"SENT".equals(attempt.get("status"))||!calls.claims().containsKey(attempt.get("invocation_id"))||calls.dispatches().containsKey(attempt.get("invocation_id")),"MODEL_RECOVERY_DISPATCH_EVIDENCE_MISSING");
            boolean unknown="SENT".equals(attempt.get("status"))||calls.dispatches().containsKey(attempt.get("invocation_id"));long reserved=num(attempt.get("reserved_tokens"));
            db.update("UPDATE review_attempts SET status=?,error_code=?,budget_settled=TRUE,lease_expires_at=NULL,finished_at=UTC_TIMESTAMP(),updated_at=UTC_TIMESTAMP(),prompt_tokens=?,completion_tokens=?,total_tokens=? WHERE id=?",unknown?"UNCERTAIN":"FAILED",unknown?"RECOVERY_DISPATCH_UNCERTAIN":"RECOVERY_BEFORE_SEND",unknown?null:0,unknown?null:0,unknown?null:0,attempt.get("id"));
            if(reserved>0)db.update("UPDATE model_daily_usage SET reserved_tokens=reserved_tokens-?,uncertain_tokens=uncertain_tokens+? WHERE user_id=? AND usage_date=?",reserved,unknown?reserved:0,attempt.get("user_id"),attempt.get("usage_date"));
            db.update("UPDATE model_cost_ledger SET status=?,estimated_amount=?,updated_at=UTC_TIMESTAMP() WHERE attempt_id=? AND status='RESERVED'",unknown?"UNRESOLVED":"ESTIMATED",unknown?null:BigDecimal.ZERO,attempt.get("id"));
        }
    }
    void synchronizeRequests()throws Exception{
        var normalizer=new ContractTextNormalizer(JSON);
        for(var payload:calls.claims().values()){
            long rid=payload.path("request_id").asLong(),cid=payload.path("contract_id").asLong(),vid=payload.path("version_id").asLong();
            boolean sent=calls.dispatches().containsKey(payload.path("invocation_id").asText());String recoveredStatus=sent?"UNCERTAIN":"FAILED",recoveredError=sent?"RECOVERY_DISPATCH_UNCERTAIN":"RECOVERY_BEFORE_SEND";
            var version=db.one("SELECT content FROM versions WHERE id=? AND contract_id=?",vid,cid);if(version==null)continue;
            String body=String.join("\n",normalizer.normalizeParagraphs(Arrays.asList(((String)version.get("content")).split("\n"))));check(sha(body).equals(payload.path("input_hash").asText()),"MODEL_RECOVERY_VERSION_CONFLICT");
            String kind=payload.path("task_kind").asText("REVIEW");var request=db.one("SELECT * FROM review_requests WHERE id=? OR (version_id=? AND task_kind=?)",rid,vid,kind);
            check(request==null||Objects.equals(request.get("task_kind"),kind),"MODEL_RECOVERY_TASK_KIND_CONFLICT");
            check(request==null||num(request.get("id"))==rid&&num(request.get("contract_id"))==cid&&num(request.get("version_id"))==vid&&Objects.equals(request.get("input_hash"),payload.path("input_hash").asText()),"MODEL_RECOVERY_REQUEST_CONFLICT");
            if(request!=null&&num(request.get("attempt_count"))==payload.path("attempt_no").asLong()){
                for(String field:List.of("provider","prompt_version","policy_version","approval_reference","approval_sha256"))check(Objects.equals(request.get(field),payload.path(field).asText()),"MODEL_RECOVERY_REQUEST_PROVENANCE_MISMATCH");
                var priorBudget=request.get("validation_budget")==null?JSON.nullNode():JSON.readTree((String)request.get("validation_budget"));var budget=payload.has("validation_budget")?payload.get("validation_budget"):JSON.nullNode();check(priorBudget.equals(budget),"MODEL_RECOVERY_VALIDATION_BUDGET_MISMATCH");
            }
            var account=db.one("SELECT id FROM users WHERE id=? AND recovery_id=?",payload.path("user_id").asLong(),payload.path("user_recovery_id").asText());Object uid=account==null?null:account.get("id");
            if(request==null)db.update("INSERT INTO review_requests(id,contract_id,version_id,user_id,user_recovery_id,input_hash,provider,model_name,prompt_version,policy_version,status,attempt_count,external_consent_at,queued_at,started_at,updated_at,approval_reference,approval_sha256,error_code,task_kind,validation_budget) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,UTC_TIMESTAMP(),?,?,?,?,?)",rid,cid,vid,uid,payload.path("user_recovery_id").asText(),payload.path("input_hash").asText(),payload.path("provider").asText(),payload.path("model").asText(),payload.path("prompt_version").asText(),payload.path("policy_version").asText(),recoveredStatus,payload.path("attempt_no").asInt(),time(payload,"consented_at"),time(payload,"queued_at"),time(payload,"claimed_at"),payload.path("approval_reference").asText(),payload.path("approval_sha256").asText(),recoveredError,kind,payload.path("validation_budget").isObject()?JSON.writeValueAsString(payload.path("validation_budget")):null);
            else if(payload.path("attempt_no").asLong()>num(request.get("attempt_count")))db.update("UPDATE review_requests SET status=?,user_id=?,user_recovery_id=?,provider=?,model_name=?,prompt_version=?,policy_version=?,attempt_count=?,approval_reference=?,approval_sha256=?,report_id=NULL,error_code=?,updated_at=UTC_TIMESTAMP() WHERE id=?",recoveredStatus,uid,payload.path("user_recovery_id").asText(),payload.path("provider").asText(),payload.path("model").asText(),payload.path("prompt_version").asText(),payload.path("policy_version").asText(),payload.path("attempt_no").asInt(),payload.path("approval_reference").asText(),payload.path("approval_sha256").asText(),recoveredError,rid);
        }
        for(var request:db.all("SELECT * FROM review_requests WHERE status IN ('QUEUED','RUNNING','UNCERTAIN','FAILED')")){
            var last=db.one("SELECT status,attempt_no FROM review_attempts WHERE request_id=? ORDER BY attempt_no DESC LIMIT 1",request.get("id"));
            boolean unknown=db.count("SELECT COUNT(*) FROM review_attempts WHERE request_id=? AND status='UNCERTAIN' AND resolution IS NULL",request.get("id"))>0;
            if(!unknown&&"FAILED".equals(request.get("status")))continue;
            String status=unknown||"UNCERTAIN".equals(request.get("status"))?"UNCERTAIN":"FAILED";
            db.update("UPDATE review_requests SET status=?,error_code=?,attempt_count=GREATEST(attempt_count,?),lease_owner=NULL,lease_expires_at=NULL,last_heartbeat_at=NULL,next_attempt_at=NULL,finished_at=UTC_TIMESTAMP(),updated_at=UTC_TIMESTAMP() WHERE id=?",status,"UNCERTAIN".equals(status)?"RECOVERY_DISPATCH_UNCERTAIN":"RECOVERY_QUEUE_CANCELLED",last==null?1:num(last.get("attempt_no")),request.get("id"));
        }
    }
    void mergeBill(JsonNode payload){
        long aid=payload.path("attempt_id").asLong();var attempt=db.one("SELECT invocation_id FROM review_attempts WHERE id=?",aid);var ledger=db.one("SELECT * FROM model_cost_ledger WHERE attempt_id=?",aid);
        check(attempt!=null&&Objects.equals(attempt.get("invocation_id"),payload.path("invocation_id").asText())&&ledger!=null,"MODEL_RECOVERY_BILL_ATTEMPT_MISSING");
        var actor=db.one("SELECT recovery_id FROM users WHERE id=?",payload.path("actor_id").asLong());check(actor==null||Objects.equals(actor.get("recovery_id"),payload.path("actor_recovery_id").asText()),"MODEL_RECOVERY_SUBJECT_CONFLICT");
        var existing=db.one("SELECT * FROM model_bill_records WHERE attempt_id=? OR reference=?",aid,payload.path("reference").asText());
        if(existing!=null)check(num(existing.get("attempt_id"))==aid&&Objects.equals(existing.get("reference"),payload.path("reference").asText())&&sameAmount(existing.get("amount"),payload.path("amount").asText())&&Objects.equals(existing.get("reason_sha256"),payload.path("reason_sha256").asText())&&num(existing.get("actor_id"))==payload.path("actor_id").asLong()&&Objects.equals(existing.get("actor_recovery_id"),payload.path("actor_recovery_id").asText())&&Objects.equals(existing.get("created_at"),payload.path("created_at").asText()),"MODEL_RECOVERY_BILL_CONFLICT");
        else db.update("INSERT INTO model_bill_records(attempt_id,reference,amount,reason,actor_id,created_at,actor_recovery_id,reason_sha256,reason_text_missing) VALUES(?,?,?,?,?,?,?,?,TRUE)",aid,payload.path("reference").asText(),payload.path("amount").asText(),"Recovered authorized bill metadata: "+reference,payload.path("actor_id").asLong(),time(payload,"created_at"),payload.path("actor_recovery_id").asText(),payload.path("reason_sha256").asText());
        db.update("UPDATE model_cost_ledger SET status='RECONCILED',actual_amount=?,updated_at=UTC_TIMESTAMP() WHERE attempt_id=?",payload.path("amount").asText(),aid);
    }
    void validateCosts(){
        for(var ledger:db.all("SELECT * FROM model_cost_ledger")){
            var attempt=db.one("SELECT * FROM review_attempts WHERE id=?",ledger.get("attempt_id"));
            check(attempt!=null&&num(attempt.get("user_id"))==num(ledger.get("user_id"))&&Objects.equals(attempt.get("usage_date"),ledger.get("usage_date"))&&"CNY".equals(ledger.get("currency")),"MODEL_RECOVERY_COST_CONFLICT");
            var inputPrice=new BigDecimal(ledger.get("input_price").toString());var outputPrice=new BigDecimal(ledger.get("output_price").toString());
            check(inputPrice.signum()>=0&&outputPrice.signum()>=0&&inputPrice.max(outputPrice).signum()>0,"MODEL_RECOVERY_COST_CONFLICT");
            var reservation=inputPrice.max(outputPrice).multiply(BigDecimal.valueOf(num(attempt.get("reserved_tokens")))).divide(new BigDecimal("1000000"),8,java.math.RoundingMode.CEILING);
            check(sameAmount(reservation,ledger.get("reserved_amount")),"MODEL_RECOVERY_COST_CONFLICT");
            String status=(String)ledger.get("status");check(!"RESERVED".equals(status),"MODEL_RECOVERY_UNSETTLED_COST");
            if("UNRESOLVED".equals(status))check(ledger.get("estimated_amount")==null&&ledger.get("actual_amount")==null,"MODEL_RECOVERY_COST_CONFLICT");
            if("ESTIMATED".equals(status)){
                check(attempt.get("prompt_tokens")!=null&&attempt.get("completion_tokens")!=null&&attempt.get("total_tokens")!=null&&num(attempt.get("prompt_tokens"))>=0&&num(attempt.get("completion_tokens"))>=0&&num(attempt.get("prompt_tokens"))+num(attempt.get("completion_tokens"))==num(attempt.get("total_tokens")),"MODEL_RECOVERY_COST_USAGE_MISSING");
                var million=new BigDecimal("1000000");var input=new BigDecimal(ledger.get("input_price").toString()).multiply(BigDecimal.valueOf(num(attempt.get("prompt_tokens")))).divide(million,8,java.math.RoundingMode.CEILING);
                var output=new BigDecimal(ledger.get("output_price").toString()).multiply(BigDecimal.valueOf(num(attempt.get("completion_tokens")))).divide(million,8,java.math.RoundingMode.CEILING);
                check(sameAmount(ledger.get("estimated_amount"),input.add(output))&&ledger.get("actual_amount")==null,"MODEL_RECOVERY_COST_CONFLICT");
            }
            if("RECONCILED".equals(status)){var bill=db.one("SELECT amount FROM model_bill_records WHERE attempt_id=?",ledger.get("attempt_id"));check(bill!=null&&sameAmount(bill.get("amount"),ledger.get("actual_amount")),"MODEL_RECOVERY_BILL_CONFLICT");}
        }
        for(var bill:db.all("SELECT * FROM model_bill_records")){
            check(db.count("SELECT COUNT(*) FROM model_cost_ledger WHERE attempt_id=? AND status='RECONCILED'",bill.get("attempt_id"))==1,"MODEL_RECOVERY_BILL_CONFLICT");
            check(bill.get("reason_sha256") instanceof String,"MODEL_RECOVERY_BILL_METADATA_MISSING");
            if(!flag(bill.get("reason_text_missing")))check(sha((String)bill.get("reason")).equals(bill.get("reason_sha256")),"MODEL_RECOVERY_BILL_CONFLICT");
        }
    }
    Map<String,Long> identifierFloors(){
        var references=Map.of("users","SELECT MAX(value) FROM (SELECT COALESCE(MAX(id),0) value FROM users UNION ALL SELECT COALESCE(MAX(user_id),0) FROM review_attempts UNION ALL SELECT COALESCE(MAX(actor_id),0) FROM model_bill_records) x",
                "contracts","SELECT GREATEST((SELECT COALESCE(MAX(id),0) FROM contracts),(SELECT COALESCE(MAX(contract_id_snapshot),0) FROM review_attempts))",
                "versions","SELECT GREATEST((SELECT COALESCE(MAX(id),0) FROM versions),(SELECT COALESCE(MAX(version_id_snapshot),0) FROM review_attempts))",
                "review_requests","SELECT GREATEST((SELECT COALESCE(MAX(id),0) FROM review_requests),(SELECT COALESCE(MAX(request_id),0) FROM review_attempts))",
                "review_attempts","SELECT COALESCE(MAX(id),0) FROM review_attempts");var floors=new LinkedHashMap<String,Long>();
        for(var reference:references.entrySet()){
            long maximum=db.count(reference.getValue());check(maximum<Long.MAX_VALUE,"MODEL_RECOVERY_IDENTIFIER_RANGE");var row=db.one("SELECT AUTO_INCREMENT next_id FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",reference.getKey());
            long next=row==null||row.get("next_id")==null?1:num(row.get("next_id"));floors.put(reference.getKey(),Math.max(next,maximum+1));
        }return floors;
    }
}
