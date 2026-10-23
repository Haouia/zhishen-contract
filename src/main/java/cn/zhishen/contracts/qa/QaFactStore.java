package cn.zhishen.contracts.qa;

import cn.zhishen.contracts.Db;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.util.*;

/**
 * Read-only access to R1 structured facts (v2 schema: contract_ai_analyses extended, review_requests task_kind='ANALYSIS')
 * and to V19 legacy analyses/reports. Every R1-dependent query is guarded: missing tables degrade, never crash.
 */
@Service
public class QaFactStore {
    private final Db db;private final ObjectMapper mapper;
    public QaFactStore(Db db,ObjectMapper mapper){this.db=db;this.mapper=mapper;}
    public boolean ready(){try{db.count("SELECT COUNT(*) FROM contract_ai_analyses");return true;}catch(Exception e){return false;}}
    public QaCoverage.State stateOf(long cid,long vid){
        if(count("SELECT COUNT(*) FROM review_requests q JOIN contract_ai_analyses a ON a.request_id=q.id WHERE q.version_id=? AND q.task_kind='ANALYSIS' AND q.status='SUCCEEDED'",vid)>0)return QaCoverage.State.ANALYZED;
        if(count("SELECT COUNT(*) FROM review_requests q JOIN contract_ai_analyses a ON a.request_id=q.id WHERE q.version_id=? AND q.task_kind='AI_ANALYSIS' AND q.status='SUCCEEDED'",vid)>0)return QaCoverage.State.ANALYZED_LEGACY;
        if(count("SELECT COUNT(*) FROM reports WHERE version_id=? AND validation_status='VALIDATED'",vid)>0)return QaCoverage.State.ANALYZED_LEGACY;
        if(count("SELECT COUNT(*) FROM review_requests WHERE version_id=?",vid)>0)return QaCoverage.State.UNKNOWN;
        if(count("SELECT COUNT(*) FROM reports WHERE version_id=?",vid)>0)return QaCoverage.State.UNKNOWN;
        return QaCoverage.State.UNANALYZED;
    }
    private long count(String sql,Object...args){try{return db.count(sql,args);}catch(Exception e){return 0;}}
    public List<Map<String,Object>> newFacts(long versionId,Set<String> codes,boolean all){
        if(!all&&codes.isEmpty())return List.of();
        String filter=all?"":" AND f.fact_code IN ("+in(codes.size())+")";
        List<Object> args=new ArrayList<>();args.add(versionId);
        if(!all)args.addAll(codes);
        try {
            return db.all("SELECT a.contract_type,a.our_role,a.review_side,a.rule_version,a.prompt_version,f.fact_code,f.label,f.status,f.value,f.source_kind,ev.paragraph_no FROM review_requests q JOIN contract_ai_analyses a ON a.request_id=q.id JOIN analysis_facts f ON f.analysis_id=a.request_id LEFT JOIN analysis_fact_evidence ev ON ev.fact_id=f.id WHERE q.version_id=? AND q.task_kind='ANALYSIS' AND q.status='SUCCEEDED'"+filter+" ORDER BY a.request_id,f.id,ev.id",args.toArray());
        } catch(Exception e) { return List.of(); }
    }
    public List<Map<String,Object>> newChecks(long versionId,Set<String> codes,boolean all){
        if(!all&&codes.isEmpty())return List.of();
        String filter=all?"":" AND c.rule_code IN ("+in(codes.size())+")";
        List<Object> args=new ArrayList<>();args.add(versionId);
        if(!all)args.addAll(codes);
        try {
            return db.all("SELECT a.contract_type,a.our_role,a.review_side,a.rule_version,c.rule_code,c.rule_label,c.outcome,c.risk_level,c.paragraph_no,c.evidence_text,c.reason,c.suggestion FROM review_requests q JOIN contract_ai_analyses a ON a.request_id=q.id JOIN analysis_checks c ON c.analysis_id=a.request_id WHERE q.version_id=? AND q.task_kind='ANALYSIS' AND q.status='SUCCEEDED'"+filter+" ORDER BY a.request_id,c.id",args.toArray());
        } catch(Exception e) { return List.of(); }
    }
    public List<Map<String,Object>> legalRefs(long versionId,Set<String> codes,boolean all){
        if(!all&&codes.isEmpty())return List.of();
        String filter=all?"":" AND r.rule_code IN ("+in(codes.size())+")";
        List<Object> args=new ArrayList<>();args.add(versionId);
        if(!all)args.addAll(codes);
        try {
            return db.all("SELECT r.rule_code,r.applicability,r.snapshot_time,ls.name,ls.issuing_authority,ls.document_no,ls.effectiveness_status,ls.fetched_at,la.article_no,la.verified FROM review_requests q JOIN contract_ai_analyses a ON a.request_id=q.id JOIN analysis_legal_refs r ON r.analysis_id=a.request_id LEFT JOIN legal_sources ls ON ls.id=r.legal_source_id LEFT JOIN legal_articles la ON la.id=r.article_id WHERE q.version_id=? AND q.task_kind='ANALYSIS' AND q.status='SUCCEEDED'"+filter+" ORDER BY a.request_id,r.id",args.toArray());
        } catch(Exception e) { return List.of(); }
    }
    private static String in(int n){return String.join(",",Collections.nCopies(n,"?"));}
    public record Legacy(List<Map<String,Object>> facts,List<Map<String,Object>> checks,boolean hasAi){}
    public Legacy legacy(long versionId){
        List<Map<String,Object>> facts=new ArrayList<>(),checks=new ArrayList<>();boolean hasAi=false;
        try {
            var ai=db.one("SELECT a.output FROM contract_ai_analyses a JOIN review_requests q ON q.id=a.request_id WHERE q.version_id=? AND q.task_kind='AI_ANALYSIS' AND q.status='SUCCEEDED' LIMIT 1",versionId);
            if(ai!=null){hasAi=true;parse(ai.get("output"),facts,checks);}
        } catch(Exception ignored) {}
        if(!hasAi){
            try {
                var report=db.one("SELECT output FROM reports WHERE version_id=? AND validation_status='VALIDATED' LIMIT 1",versionId);
                if(report!=null)parseChecks(report.get("output"),checks);
            } catch(Exception ignored) {}
        }
        return new Legacy(facts,checks,hasAi);
    }
    private void parse(Object outputJson,List<Map<String,Object>> facts,List<Map<String,Object>> checks){
        try {
            var node=mapper.readTree(String.valueOf(outputJson));
            if(node!=null&&node.has("facts"))for(var f:node.path("facts")){
                List<Integer> paragraphs=new ArrayList<>();
                if(f.has("evidence"))for(var e:f.path("evidence"))if(e.has("paragraph_no")&&e.path("paragraph_no").isNumber())paragraphs.add(e.path("paragraph_no").asInt());
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("fact_code",f.path("field").asText(""));
                row.put("label",f.path("field").asText(""));
                row.put("status",normalStatus(f.path("status").asText("")));
                row.put("value",f.path("value").isMissingNode()||f.path("value").isNull()?null:f.path("value").asText());
                row.put("source_kind","EXTRACTED");
                row.put("paragraph_nos",paragraphs);
                facts.add(row);
            }
            parseChecks(node,checks);
        } catch(Exception ignored) {}
    }
    private void parseChecks(Object outputJson,List<Map<String,Object>> checks){
        try {
            var node=mapper.readTree(String.valueOf(outputJson));
            if(node==null||!node.has("checks"))return;
            for(var c:node.path("checks")){
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("rule_code",c.path("rule_code").asText(""));
                row.put("rule_label",c.path("rule_code").asText(""));
                row.put("outcome",c.path("outcome").asText(""));
                row.put("risk_level",c.path("risk_level").isMissingNode()||c.path("risk_level").isNull()?null:c.path("risk_level").asText());
                row.put("paragraph_no",c.path("paragraph_no").isMissingNode()||c.path("paragraph_no").isNull()?null:c.path("paragraph_no").asInt());
                row.put("evidence_text",c.path("evidence_text").isMissingNode()||c.path("evidence_text").isNull()?null:c.path("evidence_text").asText());
                row.put("reason",c.path("reason").asText(""));
                row.put("suggestion",c.path("suggestion").isMissingNode()||c.path("suggestion").isNull()?null:c.path("suggestion").asText());
                checks.add(row);
            }
        } catch(Exception ignored) {}
    }
    private static String normalStatus(String s){return "Present".equals(s)?"PRESENT":s;}
}
