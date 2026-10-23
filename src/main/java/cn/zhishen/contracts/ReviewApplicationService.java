package cn.zhishen.contracts;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;
import static cn.zhishen.contracts.Values.*;

/** Durable queue + per-attempt ledger. No database transaction stays open during provider I/O. */
@Service
public class ReviewApplicationService {
    private final Db db;
    private final AuthService auth;
    private final ContractService contracts;
    private final ReviewService text;
    private final ReviewOutputValidator validator;
    private final ReviewProvider provider;
    private final ModelSettings settings;
    private final ReviewRuntimeSettings runtime;
    private final TransactionTemplate tx;
    private final Semaphore slots;
    private final ReviewPromptFactory prompts;
    private final ModelCostService costs;
    private final PilotSettings pilot;
    private final PilotReviewApproval approval;
    private final PilotModelJournal modelJournal;
    private final AiAnalysisService analyses;private final AiAnalysisValidator analysisValidator;private final AiValidationPolicy validationPolicy;

    public ReviewApplicationService(Db db,AuthService auth,ContractService contracts,ReviewService text,
                                    ReviewOutputValidator validator,ReviewProvider provider,ModelSettings settings,
                                    ReviewRuntimeSettings runtime,PlatformTransactionManager transactions,ReviewPromptFactory prompts,ModelCostService costs,PilotSettings pilot,PilotReviewApproval approval,PilotModelJournal modelJournal,AiAnalysisService analyses,AiAnalysisValidator analysisValidator,AiValidationPolicy validationPolicy) {
        this.analyses=analyses;this.analysisValidator=analysisValidator;this.validationPolicy=validationPolicy;
        this.costs=costs;
        this.pilot=pilot;
        this.approval=approval;
        this.modelJournal=modelJournal;
        this.db=db;this.auth=auth;this.contracts=contracts;this.text=text;this.validator=validator;
        this.provider=provider;this.settings=settings;this.runtime=runtime;this.tx=new TransactionTemplate(transactions);
        this.slots=new Semaphore(runtime.maxConcurrent());this.prompts=prompts;
        if ("http".equals(provider.mode()) && runtime.leaseDuration().compareTo(settings.deadline().plusSeconds(10))<=0)
            throw new IllegalArgumentException("Worker lease must exceed model deadline by more than 10 seconds");
    }
    public Map<String,Object> publicConfiguration() {
        if(pilot.enabled()&&!approval.approved())return Map.of("mode","disabled","provider","none","model","none","prompt_version","none",
                "requires_consent",false,"processing",approval.enabled()&&runtime.asynchronousFor(provider)?"async":"sync","destination_host","none","approval_controlled",approval.enabled());
        return Map.of("mode",provider.mode(),"provider",provider.providerName(),"model",provider.modelName(),"prompt_version",provider.promptVersion(),
                "requires_consent","http".equals(provider.mode()),"processing",runtime.asynchronousFor(provider)?"async":"sync",
                "destination_host","http".equals(provider.mode())?settings.endpoint().getHost():"none","approval_controlled",approval.enabled(),"analysis_enabled",pilot.enabled()&&approval.approved("AI_ANALYSIS"),"review_enabled",!pilot.enabled()||approval.approved("REVIEW"));
    }
    private record Prepared(long requestId,long versionId,long userId,String content,String hash,Map<String,Object> reused) {}
    private record Claimed(long requestId,long attemptId,long contractId,long versionId,long userId,String content,String hash,String approvalReference,String approvalHash,String kind) {}
    private static final class ClaimFailure extends RuntimeException {
        private final long requestId;
        private final ApiException error;
        private ClaimFailure(long requestId,ApiException error) {this.requestId=requestId;this.error=error;}
    }

    public Map<String,Object> review(long cid,Map<String,Object> data,String token,String csrf) {
        return submit(cid,data,token,csrf,"REVIEW");
    }
    public Map<String,Object> analyse(long cid,Map<String,Object> data,String token,String csrf){
        if(!pilot.enabled()||!"http".equals(provider.mode()))throw new ApiException(403,"AI_ANALYSIS_DISABLED","AI 分析仅对获批技术服务试点开放");
        return submit(cid,data,token,csrf,"AI_ANALYSIS");
    }
    private Map<String,Object> submit(long cid,Map<String,Object> data,String token,String csrf,String kind) {
        if(pilot.enabled()&&!approval.enabled())throw new ApiException(403,"REVIEW_DISABLED","试点环境尚未启用模型审查");
        boolean async=runtime.asynchronousFor(provider);
        if(!async && !slots.tryAcquire()) throw new ApiException(429,"REVIEW_BUSY","审查服务忙，请稍后重试");
        try {
            Prepared p=Objects.requireNonNull(tx.execute(status->prepare(cid,data,token,csrf,kind)));
            if(p.reused()!=null) return p.reused();
            if(async) return Map.of("request_id",p.requestId(),"queued",true,"status","QUEUED","reused",false,
                    "mode",provider.mode(),"provider",provider.providerName());
            try {
                Claimed claimed=Objects.requireNonNull(tx.execute(status->claimSpecific(p.requestId(),"sync-"+UUID.randomUUID())));
                return execute(claimed,true);
            } catch(ApiException e) {
                tx.executeWithoutResult(status->failQueued(p.requestId(),e));
                throw e;
            }
        } finally { if(!async) slots.release(); }
    }

    public boolean processNext(String workerId) {
        if(pilot.enabled()&&!approval.enabled())return false;
        if(!runtime.asynchronousFor(provider) || !slots.tryAcquire()) return false;
        try {
            Claimed claimed;
            try {claimed=tx.execute(status->claimNext(workerId));}
            catch(ClaimFailure failure) {
                tx.executeWithoutResult(status->failQueued(failure.requestId,failure.error));
                return false;
            }
            if(claimed==null) return false;
            execute(claimed,false);
            return true;
        } finally { slots.release(); }
    }

    private void failQueued(long id,ApiException e) {
        db.update("UPDATE review_requests SET status='FAILED',error_code=?,finished_at=?,updated_at=? WHERE id=? AND status='QUEUED'",
                e.code,Db.now(),Db.now(),id);
    }

    private Map<String,Object> execute(Claimed p,boolean propagate) {
        long started=System.nanoTime();
        ReviewResult received=null;
        try {
            tx.executeWithoutResult(status->{
                requireOwned(p);
                approval.requireBound(p.approvalReference(),p.approvalHash(),p.kind());
                if("AI_ANALYSIS".equals(p.kind())){costs.requireKnownAnalysisCosts(validationPolicy.require(p.content(),settings,costs.configuration())!=null);var request=db.one("SELECT configuration_hash FROM review_requests WHERE id=?",p.requestId());if(!configurationHash(p.kind()).equals(request.get("configuration_hash")))throw new ApiException(409,"MODEL_CONFIGURATION_CHANGED","分析政策已变化，未发送模型");}
                if("http".equals(provider.mode()))modelJournal.dispatch(p.attemptId());
                db.update("UPDATE review_attempts SET status='SENT',sent_at=?,updated_at=? WHERE id=? AND status='CLAIMED'",Db.now(),Db.now(),p.attemptId());
                db.update("UPDATE review_requests SET last_heartbeat_at=?,updated_at=? WHERE id=? AND status='RUNNING'",Db.now(),Db.now(),p.requestId());
            });
            var result=provider.review(p.content(),p.kind());
            received=result;
            var checked="AI_ANALYSIS".equals(p.kind())?analysisValidator.validate(result.output(),p.content()):validator.validate(result.output(),Arrays.asList(p.content().split("\n")));
            long elapsed=(System.nanoTime()-started)/1_000_000;
            Map<String,Object> saved=Objects.requireNonNull(tx.execute(status->complete(p,result,checked,elapsed)));
            return saved;
        } catch(ApiException e) {
            markFailure(p,e,(System.nanoTime()-started)/1_000_000,received);
            if(propagate) throw e;
            return Map.of("request_id",p.requestId(),"status",uncertain(e.code)?"UNCERTAIN":"FAILED");
        } catch(RuntimeException e) {
            ApiException safe=new ApiException(503,"MODEL_CALL_UNCERTAIN","模型调用状态不明确，请管理员核对后再处理");
            markFailure(p,safe,(System.nanoTime()-started)/1_000_000,null);
            if(propagate) throw safe;
            return Map.of("request_id",p.requestId(),"status","UNCERTAIN");
        }
    }

    private Map<String,Object> complete(Claimed p,ReviewResult result,com.fasterxml.jackson.databind.JsonNode checked,long elapsed) {
        // Same contract-first lock order as edits/deletion: finalization cannot mark a newer draft reviewed.
        var c=db.one("SELECT * FROM contracts WHERE id=? FOR UPDATE",p.contractId());
        requireOwned(p);
        var existing="AI_ANALYSIS".equals(p.kind())?null:db.one("SELECT id,mode,provider FROM reports WHERE version_id=?",p.versionId());
        long rid;
        if("AI_ANALYSIS".equals(p.kind())){analyses.save(p.requestId(),p.hash(),checked);rid=0;}
        else if(existing!=null) rid=num(existing.get("id"));
        else rid=db.insert("INSERT INTO reports(contract_id,version_id,output,sample_id,mode,provider,model_name,prompt_version,policy_version,input_hash,validation_status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,'VALIDATED',?)",
                p.contractId(),p.versionId(),text.json(checked),result.sampleId(),provider.mode(),provider.providerName(),
                result.modelName(),provider.promptVersion(),ReviewPromptFactory.POLICY_VERSION,p.hash(),Db.now());
        if(existing==null&&rid!=0)db.update("UPDATE reports SET approval_reference=?,approval_sha256=? WHERE id=?",p.approvalReference(),p.approvalHash(),rid);
        db.update("UPDATE review_requests SET status='SUCCEEDED',report_id=?,prompt_tokens=?,completion_tokens=?,total_tokens=?,latency_ms=?,finished_at=?,lease_owner=NULL,lease_expires_at=NULL,last_heartbeat_at=?,updated_at=? WHERE id=?",
                rid==0?null:rid,result.promptTokens(),result.completionTokens(),result.totalTokens(),elapsed,Db.now(),Db.now(),Db.now(),p.requestId());
        db.update("UPDATE review_attempts SET status='SUCCEEDED',prompt_tokens=?,completion_tokens=?,total_tokens=?,latency_ms=?,finished_at=?,lease_expires_at=NULL,updated_at=? WHERE id=?",
                result.promptTokens(),result.completionTokens(),result.totalTokens(),elapsed,Db.now(),Db.now(),p.attemptId());
        settleBudget(p.attemptId(),result.totalTokens(),result.totalTokens()==null);
        var latest=db.one("SELECT id FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",p.contractId());
        if(c!=null && latest!=null && num(latest.get("id"))==p.versionId() && "draft".equals(c.get("status")))
            db.update("UPDATE contracts SET status='reviewed',updated_at=? WHERE id=?",Db.now(),p.contractId());
        if(c!=null) {
            String label="mock".equals(provider.mode())?"模拟":("deepseek".equals(provider.providerName())?"DeepSeek":"AI");
            db.notify(num(c.get("owner_id")),p.contractId(),"合同"+label+"审查报告已生成");
            db.audit(p.userId(),"生成"+label+"审查报告",p.contractId());
        }
        return Map.of("id",rid==0?p.requestId():rid,"request_id",p.requestId(),"reused",existing!=null,"mode",provider.mode(),"provider",provider.providerName());
    }

    private void requireOwned(Claimed p) {
        var q=db.one("SELECT *,lease_expires_at>UTC_TIMESTAMP() live FROM review_requests WHERE id=? FOR UPDATE",p.requestId());
        var a=db.one("SELECT * FROM review_attempts WHERE id=? FOR UPDATE",p.attemptId());
        if(q==null || a==null || !"RUNNING".equals(q.get("status")) || num(q.get("live"))!=1
                || !Set.of("CLAIMED","SENT").contains(a.get("status"))
                || num(q.get("attempt_count"))!=num(a.get("attempt_no"))
                || !Objects.equals(q.get("lease_owner"),a.get("worker_id")))
            throw new ApiException(409,"REVIEW_STATE_CHANGED","审查租约或请求状态已变化");
    }

    private void markFailure(Claimed p,ApiException e,long elapsed,ReviewResult received) {
        try {
            tx.executeWithoutResult(status->{
                requireOwned(p);
                var attempt=db.one("SELECT status,sent_at FROM review_attempts WHERE id=?",p.attemptId());
                boolean neverSent="CLAIMED".equals(attempt.get("status"))&&attempt.get("sent_at")==null;
                String state=uncertain(e.code)?"UNCERTAIN":"FAILED";
                db.update("UPDATE review_requests SET status=?,error_code=?,latency_ms=?,finished_at=?,lease_owner=NULL,lease_expires_at=NULL,updated_at=? WHERE id=? AND status='RUNNING'",
                        state,e.code,elapsed,Db.now(),Db.now(),p.requestId());
                db.update("UPDATE review_attempts SET status=?,error_code=?,latency_ms=?,finished_at=?,lease_expires_at=NULL,updated_at=? WHERE id=? AND status IN ('CLAIMED','SENT')",
                        state,e.code,elapsed,Db.now(),Db.now(),p.attemptId());
                if(neverSent)db.update("UPDATE review_attempts SET prompt_tokens=0,completion_tokens=0,total_tokens=0 WHERE id=?",p.attemptId());
                boolean known="AI_ANALYSIS".equals(p.kind())&&Set.of("AI_ANALYSIS_INVALID","MODEL_OUTPUT_INVALID").contains(e.code)&&received!=null
                        &&received.promptTokens()!=null&&received.completionTokens()!=null&&received.totalTokens()!=null
                        &&received.promptTokens()>=0&&received.completionTokens()>=0&&received.totalTokens()>=received.promptTokens()
                        &&received.totalTokens()-received.promptTokens()==received.completionTokens();
                if(known){
                    db.update("UPDATE review_attempts SET prompt_tokens=?,completion_tokens=?,total_tokens=? WHERE id=?",received.promptTokens(),received.completionTokens(),received.totalTokens(),p.attemptId());
                    db.update("UPDATE review_requests SET prompt_tokens=?,completion_tokens=?,total_tokens=? WHERE id=?",received.promptTokens(),received.completionTokens(),received.totalTokens(),p.requestId());
                }
                Long used=known?received.totalTokens():null;if(neverSent)used=0L;
                settleBudget(p.attemptId(),used,!neverSent&&!known);
            });
        } catch(RuntimeException ignored) { /* Lease recovery will make unresolved SENT work UNCERTAIN. */ }
    }
    private static boolean uncertain(String code) { return code!=null && (code.endsWith("_UNCERTAIN") || code.equals("MODEL_TIMEOUT_UNCERTAIN")); }

    private void lockRuntime() { db.one("SELECT id FROM model_runtime_state WHERE id=1 FOR UPDATE"); }
    private boolean atCapacity() {
        return db.count("SELECT COUNT(*) FROM review_requests WHERE status='RUNNING'")>=runtime.maxConcurrent();
    }
    private String configurationHash() {
        return configurationHash("REVIEW");
    }
    private String configurationHash(String kind) {
        // No API key is stored. A changed destination/model/prompt requires renewed consent.
        return sha(provider.mode()+"|"+settings.endpoint()+"|"+provider.modelName()+"|"+("AI_ANALYSIS".equals(kind)?ReviewPromptFactory.ANALYSIS_VERSION:provider.promptVersion())
                +"|"+ReviewPromptFactory.POLICY_VERSION+"|"+settings.maxTokens()+"|"+prompts.configurationFingerprint(kind)+"|"+approval.fingerprint()+("AI_ANALYSIS".equals(kind)?"|"+validationPolicy.fingerprint():""));
    }
    private Claimed claimNext(String workerId) {
        lockRuntime();
        if(atCapacity()) return null;
        var row=db.one("SELECT id FROM review_requests WHERE status='QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at<=UTC_TIMESTAMP()) ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED");
        if(row==null) return null;
        long id=num(row.get("id"));
        try { return claimSpecific(id,workerId); }
        catch(ApiException e) { throw new ClaimFailure(id,e); }
    }
    private Claimed claimSpecific(long requestId,String workerId) {
        lockRuntime();
        if(atCapacity()) throw new ApiException(429,"REVIEW_BUSY","审查服务忙，请稍后重试");
        var request=db.one("SELECT * FROM review_requests WHERE id=? FOR UPDATE",requestId);
        if(request==null || !"QUEUED".equals(request.get("status"))) throw new ApiException(409,"REVIEW_STATE_CHANGED","审查请求不在等待队列中");
        String kind=(String)request.get("task_kind");
        if(!configurationHash(kind).equals(request.get("configuration_hash")))
            throw new ApiException(409,"MODEL_CONFIGURATION_CHANGED","模型配置已变化，请重新确认外发授权");
        var user=db.one("SELECT * FROM users WHERE id=? AND active=1",request.get("user_id"));
        if(user==null) throw new ApiException(409,"REVIEW_ACCESS_REVOKED","请求账号已停用");
        if(request.get("user_recovery_id")!=null&&!Objects.equals(request.get("user_recovery_id"),user.get("recovery_id")))
            throw new ApiException(409,"REVIEW_ACCESS_REVOKED","请求主体已变化，请重新核对授权");
        var contract=contracts.access(user,num(request.get("contract_id")),true,false);
        approval.requireContract(contract,kind);
        approval.requireBound((String)request.get("approval_reference"),(String)request.get("approval_sha256"),kind);
        if("archived".equals(contract.get("status"))) throw new ApiException(409,"REVIEW_CONTRACT_ARCHIVED","合同已归档，未发送模型");
        var version=db.one("SELECT content FROM versions WHERE id=?",request.get("version_id"));
        if(version==null) throw new ApiException(409,"REVIEW_INPUT_MISSING","审查版本已不存在");
        String body=String.join("\n",text.normalizeParagraphs(Arrays.asList(((String)version.get("content")).split("\n"))));
        if(!sha(body).equals(request.get("input_hash"))) throw new ApiException(409,"REVIEW_INPUT_CHANGED","审查输入校验失败");
        if("AI_ANALYSIS".equals(kind))costs.requireKnownAnalysisCosts(validationPolicy.require(body,settings,costs.configuration())!=null);
        long reservation="http".equals(provider.mode())?settings.maxTokens()+bytes(text.json(prompts.messages(body,kind))).length+1024L:0;
        String day=String.valueOf(db.one("SELECT UTC_DATE() day").get("day"));
        reserveBudget(num(request.get("user_id")),day,reservation,(String)user.get("recovery_id"));
        Timestamp now=Db.now();
        Timestamp lease=Timestamp.from(Instant.now().plus(runtime.leaseDuration()).truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        long attemptId=db.insert("INSERT INTO review_attempts(request_id,contract_id_snapshot,version_id_snapshot,user_id,attempt_no,invocation_id,provider,model_name,worker_id,status,reserved_tokens,usage_date,claimed_at,lease_expires_at,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,'CLAIMED',?,?,?,?,?,?)",
                requestId,request.get("contract_id"),request.get("version_id"),request.get("user_id"),request.get("attempt_count"),UUID.randomUUID().toString(),request.get("provider"),request.get("model_name"),workerId,reservation,day,now,lease,now,now);
        costs.reserve(attemptId,num(request.get("user_id")),day,reservation,"http".equals(provider.mode()));
        db.update("UPDATE review_attempts SET task_kind=? WHERE id=?",kind,attemptId);
        db.update("UPDATE review_attempts SET approval_reference=?,approval_sha256=? WHERE id=?",request.get("approval_reference"),request.get("approval_sha256"),attemptId);
        if("http".equals(provider.mode()))modelJournal.claim(attemptId);
        db.update("UPDATE review_requests SET status='RUNNING',lease_owner=?,lease_expires_at=?,last_heartbeat_at=?,started_at=?,updated_at=? WHERE id=? AND status='QUEUED'",
                workerId,lease,now,now,now,requestId);
        return new Claimed(requestId,attemptId,num(request.get("contract_id")),num(request.get("version_id")),num(request.get("user_id")),body,String.valueOf(request.get("input_hash")),(String)request.get("approval_reference"),(String)request.get("approval_sha256"),kind);
    }

    private void reserveBudget(long uid,String day,long reservation,String identity) {
        if(!"http".equals(provider.mode())) return;
        var usage=db.one("SELECT * FROM model_daily_usage WHERE user_id=? AND usage_date=? FOR UPDATE",uid,day);
        if(usage!=null&&usage.get("user_recovery_id")!=null&&!Objects.equals(identity,usage.get("user_recovery_id")))
            throw new ApiException(409,"MODEL_USAGE_SUBJECT_CHANGED","历史用量主体不匹配，请管理员核对恢复记录");
        long attempts=usage==null?0:num(usage.get("attempts"));
        long reserved=usage==null?0:num(usage.get("reserved_tokens"));
        long consumed=usage==null?0:num(usage.get("consumed_tokens"));
        long uncertainTokens=usage==null?0:num(usage.get("uncertain_tokens"));
        if(attempts>=runtime.dailyAttemptLimit()) throw new ApiException(429,"MODEL_DAILY_QUOTA","今日模型调用次数额度已用完");
        if(reserved+consumed+uncertainTokens+reservation>runtime.dailyTokenLimit())
            throw new ApiException(429,"MODEL_DAILY_TOKEN_BUDGET","今日模型 Token 预算不足，任务未发送");
        db.update("INSERT INTO model_daily_usage(user_id,usage_date,attempts,reserved_tokens,user_recovery_id) VALUES(?,?,1,?,?) ON DUPLICATE KEY UPDATE attempts=attempts+1,reserved_tokens=reserved_tokens+VALUES(reserved_tokens),user_recovery_id=COALESCE(user_recovery_id,VALUES(user_recovery_id))",uid,day,reservation,identity);
    }
    private void settleBudget(long attemptId,Long total,boolean ambiguous) {
        var a=db.one("SELECT * FROM review_attempts WHERE id=? FOR UPDATE",attemptId);
        if(a==null || db.update("UPDATE review_attempts SET budget_settled=TRUE WHERE id=? AND budget_settled=FALSE",attemptId)==0) return;
        costs.settle(attemptId,ambiguous);
        long reservation=num(a.get("reserved_tokens"));
        if(reservation==0) return;
        db.update("UPDATE model_daily_usage SET reserved_tokens=reserved_tokens-?,consumed_tokens=consumed_tokens+?,uncertain_tokens=uncertain_tokens+? WHERE user_id=? AND usage_date=?",
                reservation,ambiguous?0:Math.max(0,total==null?0:total),ambiguous?reservation:0,a.get("user_id"),a.get("usage_date"));
    }

    public void recoverExpiredLeases() {
        tx.executeWithoutResult(status->{
            var expired=db.all("SELECT id,user_id FROM review_requests WHERE status='RUNNING' AND lease_expires_at<UTC_TIMESTAMP() FOR UPDATE SKIP LOCKED");
            for(var row:expired) {
                long rid=num(row.get("id")),uid=num(row.get("user_id"));
                db.update("UPDATE review_requests SET status='UNCERTAIN',error_code='WORKER_LEASE_EXPIRED',finished_at=?,lease_owner=NULL,lease_expires_at=NULL,updated_at=? WHERE id=? AND status='RUNNING'",Db.now(),Db.now(),rid);
                var attempts=db.all("SELECT id FROM review_attempts WHERE request_id=? AND status IN ('CLAIMED','SENT') FOR UPDATE",rid);
                db.update("UPDATE review_attempts SET status='UNCERTAIN',error_code='WORKER_LEASE_EXPIRED',finished_at=?,lease_expires_at=NULL,updated_at=? WHERE request_id=? AND status IN ('CLAIMED','SENT')",Db.now(),Db.now(),rid);
                for(var attempt:attempts) settleBudget(num(attempt.get("id")),null,true);
            }
        });
    }

    public Map<String,Object> requestStatus(Map<String,Object> u,long requestId) {
        var q=db.one("SELECT id,contract_id,version_id,status,error_code,attempt_count,report_id,approval_reference,approval_sha256,queued_at,started_at,finished_at,updated_at FROM review_requests WHERE id=?",requestId);
        if(q==null) throw new ApiException(404,"NOT_FOUND","审查请求不存在或无权访问");
        contracts.access(u,num(q.get("contract_id")),false,false);
        return q;
    }

    public Map<String,Object> adminStatus(Map<String,Object> u) {
        if(!"admin".equals(u.get("role"))) throw new ApiException(403,"FORBIDDEN","需要管理员权限");
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("configuration",Map.of("processing",runtime.asynchronousFor(provider)?"async":"sync","worker_enabled",runtime.workerEnabled(),"max_concurrent",runtime.maxConcurrent(),"daily_attempt_limit",runtime.dailyAttemptLimit(),"daily_token_limit",runtime.dailyTokenLimit(),"provider",provider.providerName(),"model",provider.modelName()));
        out.put("counts",db.all("SELECT status,COUNT(*) count FROM review_requests GROUP BY status ORDER BY status"));
        out.put("usage",db.all("SELECT m.*,COALESCE(u.name,CONCAT('历史主体 #',m.user_id)) user_name FROM model_daily_usage m LEFT JOIN users u ON u.id=m.user_id AND u.recovery_id=m.user_recovery_id ORDER BY usage_date DESC,user_id LIMIT 100"));
        out.put("requests",db.all("SELECT q.id,q.contract_id,q.version_id,q.user_id,q.user_recovery_id,COALESCE(u.name,'历史提交人未恢复') user_name,c.title contract_title,q.provider,q.model_name,q.status,q.attempt_count,q.approval_reference,q.approval_sha256,q.error_code,q.prompt_tokens,q.completion_tokens,q.total_tokens,q.latency_ms,q.queued_at,q.started_at,q.finished_at,q.updated_at FROM review_requests q LEFT JOIN users u ON u.id=q.user_id LEFT JOIN contracts c ON c.id=q.contract_id ORDER BY q.id DESC LIMIT 200"));
        out.put("attempts",db.all("SELECT id,request_id,user_id,attempt_no,invocation_id,provider,model_name,worker_id,status,user_recovery_id,contract_recovery_id,reserved_tokens,usage_date,budget_settled,approval_reference,approval_sha256,resolution,resolution_reason,resolved_by,resolved_at,prompt_tokens,completion_tokens,total_tokens,latency_ms,error_code,claimed_at,sent_at,finished_at FROM review_attempts ORDER BY id DESC LIMIT 200"));
        return out;
    }
    public Map<String,Object> resolveUncertain(Map<String,Object> u,long requestId,Map<String,Object> data) {
        if(!"admin".equals(u.get("role"))) throw new ApiException(403,"FORBIDDEN","需要管理员权限");
        String resolution=choice(data,"resolution","failed","succeeded");
        String reason=Values.text(data,"reason",500,true);
        if(!Boolean.TRUE.equals(data.get("billing_acknowledged")))
            throw new ApiException(400,"BILLING_ACK_REQUIRED","必须确认供应商可能已计费，核对操作不会退还预算");
        var q=db.one("SELECT * FROM review_requests WHERE id=? FOR UPDATE",requestId);
        if(q==null) throw new ApiException(404,"审查请求不存在");
        if(!"UNCERTAIN".equals(q.get("status"))) throw new ApiException(409,"仅能处理待核对请求");
        if("succeeded".equals(resolution)) {
            if("AI_ANALYSIS".equals(q.get("task_kind"))){
                if(db.count("SELECT COUNT(*) FROM contract_ai_analyses WHERE request_id=?",requestId)!=1)throw new ApiException(409,"没有已校验分析，不能标记为成功");
                db.update("UPDATE review_requests SET status='SUCCEEDED',error_code='ADMIN_RECONCILED',finished_at=?,updated_at=? WHERE id=?",Db.now(),Db.now(),requestId);
            }else{
            var report=db.one("SELECT id FROM reports WHERE validation_status='VALIDATED' AND version_id=?",q.get("version_id"));
            if(report==null) throw new ApiException(409,"没有已校验报告，不能标记为成功");
            db.update("UPDATE review_requests SET status='SUCCEEDED',report_id=?,error_code='ADMIN_RECONCILED',finished_at=?,updated_at=? WHERE id=?",report.get("id"),Db.now(),Db.now(),requestId);
            }
        } else {
            db.update("UPDATE review_requests SET status='FAILED',error_code='ADMIN_RECONCILED_FAILED',finished_at=?,updated_at=? WHERE id=?",Db.now(),Db.now(),requestId);
        }
        db.update("UPDATE review_attempts SET resolution=?,resolution_reason=?,resolved_by=?,resolved_at=?,updated_at=? WHERE request_id=? AND status='UNCERTAIN' AND resolution IS NULL",
                resolution,reason,u.get("id"),Db.now(),Db.now(),requestId);
        db.audit(num(u.get("id")),"核对模型请求为"+resolution,requestId);
        return Map.of("ok",true,"status","succeeded".equals(resolution)?"SUCCEEDED":"FAILED");
    }

    private Prepared prepare(long cid,Map<String,Object> data,String token,String csrf,String kind) {
        var u=auth.authorize(token,csrf,true);
        var c=contracts.access(u,cid,true,true);
        var grant=approval.requireContract(c,kind);
        if("AI_ANALYSIS".equals(kind)&&!"技术服务".equals(c.get("category")))throw new ApiException(403,"AI_CATEGORY_UNSUPPORTED","首版仅支持技术服务合同");
        if("archived".equals(c.get("status"))) throw new ApiException(409,"请先恢复归档合同");
        var v=db.one("SELECT * FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",cid);
        long vid=num(v.get("id")),uid=num(u.get("id"));
        if(data.containsKey("version_id") && id(data.get("version_id"))!=vid)
            throw new ApiException(409,"VERSION_CHANGED","合同版本已变化，请刷新后确认要审查的正文");
        var old="AI_ANALYSIS".equals(kind)?db.one("SELECT q.id,q.provider,'http' mode,q.model_name,q.prompt_version FROM contract_ai_analyses a JOIN review_requests q ON q.id=a.request_id WHERE q.version_id=?",vid):db.one("SELECT id,mode,provider,model_name,prompt_version FROM reports WHERE version_id=?",vid);
        if(old!=null) {
            if(!provider.mode().equals(old.get("mode"))) throw new ApiException(409,"REVIEW_MODE_CHANGED","当前版本已有另一模式的报告；不会覆盖或冒充新报告，请使用新合同或新版本");
            return new Prepared(0,vid,uid,"","",Map.of("id",old.get("id"),"reused",true,"mode",old.get("mode"),"provider",old.get("provider")));
        }
        boolean real="http".equals(provider.mode());
        if(real && (!Boolean.TRUE.equals(data.get("external_processing_consent")) || !data.containsKey("version_id")))
            throw new ApiException(400,"MODEL_CONSENT_REQUIRED","需确认当前版本正文发送至配置的模型服务，并明确提交 version_id");
        // The contract row already serializes submissions; an absent-row gap lock deadlocks unrelated first requests.
        var existing=db.one("SELECT * FROM review_requests WHERE version_id=? AND task_kind=?",vid,kind);
        if(existing!=null) {
            String state=(String)existing.get("status");
            if(Set.of("QUEUED","RUNNING","UNCERTAIN").contains(state)) throw new ApiException(409,"REVIEW_"+state,"该版本已有等待、处理中或待核对请求，请勿重复调用");
            if(!"FAILED".equals(state)) throw new ApiException(409,"REVIEW_STATE_CHANGED","审查状态异常，请管理员核对");
            if(!Boolean.TRUE.equals(data.get("retry_failed"))) throw new ApiException(409,"REVIEW_RETRY_CONFIRMATION_REQUIRED","上次审查失败；再次调用可能产生费用，需要明确确认重试");
        }
        if(db.count("SELECT COUNT(*) FROM review_requests WHERE user_id=? AND status IN ('QUEUED','RUNNING')",uid)>0)
            throw new ApiException(429,"USER_REVIEW_BUSY","当前账号已有审查请求正在等待或处理");
        String body=String.join("\n",text.normalizeParagraphs(Arrays.asList(((String)v.get("content")).split("\n"))));
        var validation="AI_ANALYSIS".equals(kind)?validationPolicy.require(body,settings,costs.configuration()):null;
        String hash=sha(body);long requestId;Timestamp now=Db.now();
        String prompt="AI_ANALYSIS".equals(kind)?ReviewPromptFactory.ANALYSIS_VERSION:provider.promptVersion();
        if(existing==null) requestId=db.insert("INSERT INTO review_requests(contract_id,version_id,user_id,input_hash,provider,model_name,prompt_version,policy_version,status,attempt_count,external_consent_at,queued_at,started_at,updated_at,task_kind) VALUES(?,?,?,?,?,?,?,?,'QUEUED',1,?,?,?,?,?)",
                    cid,vid,uid,hash,provider.providerName(),provider.modelName(),prompt,ReviewPromptFactory.POLICY_VERSION,real?now:null,now,now,now,kind);
        else {
            requestId=num(existing.get("id"));
            db.update("UPDATE review_requests SET user_id=?,input_hash=?,provider=?,model_name=?,prompt_version=?,policy_version=?,status='QUEUED',attempt_count=attempt_count+1,external_consent_at=?,queued_at=?,lease_owner=NULL,lease_expires_at=NULL,last_heartbeat_at=NULL,next_attempt_at=NULL,error_code=NULL,report_id=NULL,finished_at=NULL,updated_at=? WHERE id=?",
                    uid,hash,provider.providerName(),provider.modelName(),prompt,ReviewPromptFactory.POLICY_VERSION,real?now:null,now,now,requestId);
        }
        db.update("UPDATE review_requests SET task_kind=?,validation_budget=?,configuration_hash=?,approval_reference=?,approval_sha256=?,user_recovery_id=?,prompt_tokens=NULL,completion_tokens=NULL,total_tokens=NULL,latency_ms=NULL WHERE id=?",kind,validation==null?null:text.json(validation),configurationHash(kind),grant==null?null:grant.reference(),grant==null?null:grant.sha256(),u.get("recovery_id"),requestId);
        db.audit(uid,real?"确认模型外发并排队审查":"排队模拟审查",requestId);
        return new Prepared(requestId,vid,uid,body,hash,null);
    }
}
