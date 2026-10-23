package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.zhishen.contracts.Values.*;

/** Analysis artifacts and human decisions; callers provide the short database transaction. */
@Service
public class AiAnalysisService {
    private final Db db;private final ContractService contracts;private final ReviewService text;
    public AiAnalysisService(Db db,ContractService contracts,ReviewService text){this.db=db;this.contracts=contracts;this.text=text;}
    public void save(long requestId,String inputHash,JsonNode output){
        db.update("INSERT INTO contract_ai_analyses(request_id,input_hash,review_side,output,created_at) VALUES(?,?,'PARTY_B',?,?)",requestId,inputHash,text.json(output),Db.now());
        for(var revision:output.path("revisions"))db.update("INSERT INTO ai_revision_candidates(id,analysis_id,rule_code,paragraph_no,original_text,replacement_text,reason) VALUES(?,?,?,?,?,?,?)",UUID.randomUUID().toString(),requestId,revision.path("rule_code").asText(),revision.path("paragraph_no").asInt(),revision.path("original_text").asText(),revision.path("replacement_text").asText(),revision.path("reason").asText());
    }
    private Map<String,Object> request(Map<String,Object> user,long id,boolean edit){
        var request=db.one("SELECT * FROM review_requests WHERE id=? AND task_kind='AI_ANALYSIS'",id);
        if(request==null)throw new ApiException(404,"NOT_FOUND","分析不存在或无权访问");
        contracts.access(user,num(request.get("contract_id")),edit,edit);return request;
    }
    public Map<String,Object> detail(Map<String,Object> user,long id){
        var request=request(user,id,false);var result=new LinkedHashMap<String,Object>();
        for(String key:List.of("id","contract_id","version_id","input_hash","status","error_code","attempt_count","provider","model_name","prompt_version","policy_version","approval_reference","approval_sha256","queued_at","finished_at"))result.put(key,request.get(key));
        result.put("review_side","PARTY_B");var analysis=db.one("SELECT output FROM contract_ai_analyses WHERE request_id=?",id);
        result.put("output",analysis==null?null:text.parse((String)analysis.get("output")));
        result.put("candidates",db.all("SELECT * FROM ai_revision_candidates WHERE analysis_id=? ORDER BY paragraph_no",id));
        result.put("reviews",db.all("SELECT r.* FROM ai_revision_reviews r JOIN ai_revision_candidates c ON c.id=r.candidate_id WHERE c.analysis_id=? ORDER BY r.id",id));
        result.put("adoption",db.one("SELECT version_id,candidate_ids,created_at FROM ai_revision_adoptions WHERE analysis_id=?",id));
        var version=db.one("SELECT content,number FROM versions WHERE id=?",request.get("version_id"));result.put("source_version",version);
        result.put("is_latest",num(request.get("version_id"))==db.count("SELECT MAX(id) FROM versions WHERE contract_id=?",request.get("contract_id")));return result;
    }
    public Map<String,Object> review(Map<String,Object> user,String candidateId,Map<String,Object> data){
        if(!Set.of("admin","reviewer").contains(user.get("role")))throw new ApiException(403,"FORBIDDEN","仅复核员或管理员可确认修改候选");
        var candidate=db.one("SELECT * FROM ai_revision_candidates WHERE id=?",candidateId);if(candidate==null)throw new ApiException(404,"NOT_FOUND","修改候选不存在或无权访问");
        var request=request(user,num(candidate.get("analysis_id")),false);contracts.access(user,num(request.get("contract_id")),false,true);current(request);
        if(db.count("SELECT COUNT(*) FROM ai_revision_adoptions WHERE analysis_id=?",request.get("id"))>0)throw new ApiException(409,"AI_ANALYSIS_ADOPTED","此分析已生成新版本");
        candidate=db.one("SELECT * FROM ai_revision_candidates WHERE id=? FOR UPDATE",candidateId);
        String decision=choice(data,"decision","accepted","rejected"),reason=Values.text(data,"reason",1000,true);
        db.update("INSERT INTO ai_revision_reviews(candidate_id,actor_id,actor_recovery_id,decision,reason,created_at) VALUES(?,?,?,?,?,?)",candidateId,user.get("id"),user.get("recovery_id"),decision,reason,Db.now());
        db.update("UPDATE ai_revision_candidates SET review_status=? WHERE id=?",decision,candidateId);db.audit(num(user.get("id")),"复核 AI 修改候选 "+decision,candidateId);return ok();
    }
    private void current(Map<String,Object> request){
        if(!"SUCCEEDED".equals(request.get("status"))||db.count("SELECT COUNT(*) FROM contract_ai_analyses WHERE request_id=?",request.get("id"))!=1)throw new ApiException(409,"AI_ANALYSIS_NOT_READY","尚无完整分析");
        var latest=db.one("SELECT id FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1 FOR UPDATE",request.get("contract_id"));
        if(latest==null||num(request.get("version_id"))!=num(latest.get("id")))throw new ApiException(409,"AI_ANALYSIS_STALE","合同已有新版本，请重新分析");
        var version=db.one("SELECT content FROM versions WHERE id=?",request.get("version_id"));
        if(version==null||!sha((String)version.get("content")).equals(request.get("input_hash")))throw new ApiException(409,"AI_ANALYSIS_STALE","分析输入摘要已变化");
    }
    public Map<String,Object> adopt(Map<String,Object> user,long id,Map<String,Object> data,boolean preview){
        var request=request(user,id,true);String input=Values.text(data,"input_hash",64,true);
        if(id(data.get("version_id"))!=num(request.get("version_id"))||!input.equals(request.get("input_hash")))throw new ApiException(409,"AI_ANALYSIS_STALE","所确认版本与分析不一致");
        var values=data.get("candidate_ids");if(!(values instanceof List<?> list)||list.isEmpty()||list.size()>5)throw new ApiException(400,"INVALID_SELECTION","请选择1至5条修改候选");
        var ids=new TreeSet<String>();for(Object value:(List<?>)values){if(!(value instanceof String key)||!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||!ids.add(key))throw new ApiException(400,"INVALID_SELECTION","修改候选标识无效或重复");}
        String selection=sha(input+"\n"+String.join("\n",ids));var prior=db.one("SELECT * FROM ai_revision_adoptions WHERE analysis_id=?",id);
        if(prior!=null){if(!selection.equals(prior.get("selection_sha256")))throw new ApiException(409,"AI_ANALYSIS_ADOPTED","此分析已采纳其他候选集合");return Map.of("version_id",prior.get("version_id"),"reused",true);}
        current(request);var contract=db.one("SELECT status FROM contracts WHERE id=?",request.get("contract_id"));
        if(Set.of("in_review","archived").contains(contract.get("status")))throw new ApiException(409,"CONTRACT_NOT_EDITABLE","复核中或归档合同不能生成版本");
        var source=db.one("SELECT number,content FROM versions WHERE id=?",request.get("version_id"));if(num(source.get("number"))>=50)throw new ApiException(409,"VERSION_LIMIT","最多保留50个版本");
        var paragraphs=new ArrayList<>(Arrays.asList(((String)source.get("content")).split("\n")));var changes=new ArrayList<Map<String,Object>>();
        for(String key:ids){
            var candidate=db.one("SELECT * FROM ai_revision_candidates WHERE id=? AND analysis_id=? FOR UPDATE",key,id);
            if(candidate==null||!"accepted".equals(candidate.get("review_status")))throw new ApiException(409,"AI_REVISION_NOT_ACCEPTED","所选候选尚未由复核员确认");
            var decision=db.one("SELECT * FROM ai_revision_reviews WHERE candidate_id=? ORDER BY id DESC LIMIT 1 FOR UPDATE",key);
            var reviewer=decision==null?null:db.one("SELECT * FROM users WHERE id=? AND recovery_id=? AND active=1 AND credential_reset_required=0 FOR UPDATE",decision.get("actor_id"),decision.get("actor_recovery_id"));
            if(reviewer==null||!Set.of("admin","reviewer").contains(reviewer.get("role")))throw new ApiException(409,"AI_REVIEWER_REVOKED","复核人状态已变化，请重新复核");
            contracts.access(reviewer,num(request.get("contract_id")),false,true);
            int index=(int)num(candidate.get("paragraph_no"))-1;if(index<0||index>=paragraphs.size()||!paragraphs.get(index).equals(candidate.get("original_text")))throw new ApiException(409,"AI_ANALYSIS_STALE","原段落已变化");
            paragraphs.set(index,(String)candidate.get("replacement_text"));changes.add(candidate);
        }
        String content=text.content(Map.of("content",String.join("\n",paragraphs)));
        if(preview)return Map.of("version_id",request.get("version_id"),"input_hash",input,"content",content,"changes",changes,"reused",false);
        long version=db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,?,?,?,?)",request.get("contract_id"),num(source.get("number"))+1,content,"逐条采纳 AI 候选 · 分析 "+id,Db.now());
        db.update("INSERT INTO ai_revision_adoptions(analysis_id,selection_sha256,candidate_ids,version_id,actor_id,created_at) VALUES(?,?,?,?,?,?)",id,selection,text.json(ids),version,user.get("id"),Db.now());
        db.update("UPDATE contracts SET status='draft',updated_at=? WHERE id=?",Db.now(),request.get("contract_id"));db.audit(num(user.get("id")),"采纳 AI 候选生成版本",id+":"+version);return Map.of("version_id",version,"reused",false);
    }
}
