package cn.zhishen.contracts;

import org.springframework.stereotype.Service;
import java.util.*;
import java.time.*;
import static cn.zhishen.contracts.Values.*;

@Service
public class ContractService {
    private final Db db;private final ReviewService review;private final PilotSettings pilot;private final PilotDeletionJournal deletionJournal;
    public ContractService(Db db,ReviewService review,PilotSettings pilot,PilotDeletionJournal deletionJournal){this.db=db;this.review=review;this.pilot=pilot;this.deletionJournal=deletionJournal;}
    public Map<String,Object> access(Map<String,Object>u,long cid,boolean edit,boolean lock) {
        var c=db.one("SELECT * FROM contracts WHERE id=?"+(lock?" FOR UPDATE":""),cid);
        if(c==null)throw new ApiException(404,"NOT_FOUND","合同不存在或无权访问");
        pilot.requireContract(c);
        long uid=num(u.get("id"));boolean allowed="admin".equals(u.get("role"))||num(c.get("owner_id"))==uid;
        if(!allowed&&!edit) {
            // Current locking reads for mutations: never reuse a pre-revocation MVCC snapshot.
            String suffix=lock?" FOR UPDATE":"";
            allowed=db.one("SELECT user_id FROM contract_members WHERE contract_id=? AND user_id=? AND active=1 AND (expires_at IS NULL OR expires_at>UTC_TIMESTAMP())"+suffix,cid,uid)!=null
                ||db.one("SELECT id FROM tasks WHERE contract_id=? AND assignee_id=? AND status='pending'"+suffix,cid,uid)!=null;
        }
        if(!allowed)throw new ApiException(404,"NOT_FOUND","合同不存在或无权访问");return c;
    }
    /** Trusted alias c only; bind the current user id three times. */
    public static String activeScope() {return "(c.retention_until IS NULL OR c.retention_until>=UTC_DATE())";}
    public static String readScope() {
        return activeScope()+" AND (c.owner_id=? OR EXISTS(SELECT 1 FROM contract_members m WHERE m.contract_id=c.id AND m.user_id=? AND m.active=1 AND (m.expires_at IS NULL OR m.expires_at>UTC_TIMESTAMP())) OR EXISTS(SELECT 1 FROM tasks rt WHERE rt.contract_id=c.id AND rt.assignee_id=? AND rt.status='pending'))";
    }
    public Map<String,Object> members(Map<String,Object>u,long cid) {
        access(u,cid,true,false);
        return Map.of("members",db.all("SELECT m.user_id,m.role,m.active,m.granted_by,m.granted_at,m.expires_at,m.revoked_by,m.revoked_at,u.username,u.name,u.active user_active FROM contract_members m JOIN users u ON u.id=m.user_id WHERE m.contract_id=? ORDER BY m.active DESC,m.user_id",cid));
    }
    public Map<String,Object> grantMember(Map<String,Object>u,long cid,Map<String,Object>d) {
        var c=access(u,cid,true,true);
        String username=text(d,"username",40,true);
        Object expiry=null;
        if(d.get("expires_at")!=null && !"".equals(d.get("expires_at"))) {
            try {var now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);var instant=Instant.parse(text(d,"expires_at",40,true)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
                if(!instant.isAfter(now) || instant.isAfter(now.plus(366,java.time.temporal.ChronoUnit.DAYS)))throw new IllegalArgumentException();
                expiry=java.sql.Timestamp.from(instant);
            } catch(Exception e) {throw new ApiException(400,"有效期须为未来 366 天内的 UTC 时间");}
        }
        if(d.containsKey("role"))choice(d,"role","viewer");
        var target=db.one("SELECT id,role FROM users WHERE username=? AND active=1 FOR UPDATE",username);
        if(target==null)throw new ApiException(400,"请输入启用用户的准确账号");
        long uid=num(target.get("id")),actor=num(u.get("id"));
        if(uid==num(c.get("owner_id"))||"admin".equals(target.get("role")))throw new ApiException(400,"所有者和管理员已具备权限，无需单独授权");
        var member=db.one("SELECT active,expires_at FROM contract_members WHERE contract_id=? AND user_id=? FOR UPDATE",cid,uid);
        String expiryString=expiry==null?null:((java.sql.Timestamp)expiry).toInstant().toString();
        if(member!=null&&num(member.get("active"))==1&&Objects.equals(member.get("expires_at"),expiryString))return ok();
        db.update("INSERT INTO contract_members(contract_id,user_id,role,active,granted_by,granted_at,expires_at) VALUES(?,?,'viewer',1,?,?,?) ON DUPLICATE KEY UPDATE active=1,role='viewer',granted_by=VALUES(granted_by),granted_at=VALUES(granted_at),revoked_by=NULL,revoked_at=NULL,expires_at=VALUES(expires_at)",cid,uid,actor,Db.now(),expiry);
        db.audit(actor,"授权合同成员",cid+":"+uid);db.notify(uid,cid,"你获得了一份合同的协作查看权限");return ok();
    }
    public Map<String,Object> revokeMember(Map<String,Object>u,long cid,long uid) {
        var c=access(u,cid,true,true);
        var target=db.one("SELECT role FROM users WHERE id=?",uid);
        if(uid==num(c.get("owner_id"))||(target!=null&&"admin".equals(target.get("role"))))throw new ApiException(400,"不能通过成员管理撤销所有者或管理员权限");
        if(db.one("SELECT id FROM tasks WHERE contract_id=? AND assignee_id=? AND status='pending' FOR UPDATE",cid,uid)!=null)
            throw new ApiException(409,"该成员仍有待处理复核任务，请先完成、取消或转派复核，再撤销访问权限");
        long actor=num(u.get("id"));
        if(db.update("UPDATE contract_members SET active=0,revoked_by=?,revoked_at=? WHERE contract_id=? AND user_id=? AND active=1",actor,Db.now(),cid,uid)>0)
            db.audit(actor,"撤销合同成员",cid+":"+uid);
        return ok();
    }
    private Object project(Map<String,Object>u,Map<String,Object>d) {
        Object pid=d.get("project_id");if(pid!=null) {
            id(pid);if(db.one("SELECT id FROM projects WHERE id=? AND (owner_id=? OR ?='admin') FOR UPDATE",pid,u.get("id"),u.get("role"))==null)throw new ApiException(400,"项目不存在或无权访问");
        }return pid;
    }
    private String category(Map<String,Object>d) {return pilot.category(d);}
    public Map<String,Object> create(Map<String,Object>u,Map<String,Object>d) {
        return create(u,d,"manual");
    }
    public Map<String,Object> create(Map<String,Object>u,Map<String,Object>d,String sourceChannel) {
        if("reviewer".equals(u.get("role")))throw new ApiException(403,"复核员不能创建合同");
        long uid=num(u.get("id"));if(db.count("SELECT COUNT(*) FROM contracts WHERE owner_id=?",uid)>=100)throw new ApiException(409,"演示每个账号最多100份合同");
        if(pilot.enabled()){pilot.clientId(d);pilot.category(d);pilot.authorizationReference(d);}
        String body=review.content(d);
        if(pilot.enabled()&&d.containsKey("draft_template"))throw new ApiException(403,"DRAFT_DISABLED","试点环境不接受演示草稿");
        String note=d.containsKey("draft_template")?"演示草稿 · "+choice(d,"draft_template",DraftService.TEMPLATE):"初始版本";
        long cid=db.insert("INSERT INTO contracts(owner_id,project_id,title,counterparty,category,client_id,source_channel,authorization_reference,retention_until,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",uid,project(u,d),text(d,"title",120,true),text(d,"counterparty",120,false),category(d),pilot.clientId(d),pilot.enabled()?sourceChannel:null,pilot.authorizationReference(d),pilot.retentionUntil(),Db.now(),Db.now());
        db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,1,?,?,?)",cid,body,note,Db.now());db.audit(uid,"创建合同",cid);return Map.of("id",cid);
    }
    public Map<String,Object> metadata(Map<String,Object>u,long cid,Map<String,Object>d) {
        var c=access(u,cid,true,true);editable(c);
        db.update("UPDATE contracts SET title=?,counterparty=?,category=?,project_id=?,updated_at=? WHERE id=?",text(d,"title",120,true),text(d,"counterparty",120,false),category(d),project(u,d),Db.now(),cid);
        db.audit(num(u.get("id")),"编辑合同资料",cid);return ok();
    }
    private void editable(Map<String,Object>c) {if(Set.of("archived","in_review").contains(c.get("status")))throw new ApiException(409,"复核中或归档合同不能修改");}
    public void parseReports(List<Map<String,Object>>reports) {reports.forEach(r->r.put("output",review.parse((String)r.get("output"))));}
    public Map<String,Object> detail(Map<String,Object>u,long cid) {
        var c=access(u,cid,false,false);var reports=db.all("SELECT * FROM reports WHERE contract_id=? ORDER BY id DESC",cid);parseReports(reports);
        var tasks=db.all("SELECT t.*,u.name assignee_name FROM tasks t JOIN users u ON u.id=t.assignee_id WHERE contract_id=? ORDER BY t.id DESC",cid);
        var events=db.all("SELECT e.id,e.task_id,e.actor_id,e.action,e.reason,e.created_at,u.name actor_name,t.title task_title FROM task_events e JOIN tasks t ON t.id=e.task_id JOIN users u ON u.id=e.actor_id WHERE t.contract_id=? ORDER BY e.id DESC",cid);
        return Map.of("contract",c,"versions",db.all("SELECT * FROM versions WHERE contract_id=? ORDER BY number DESC",cid),"source_files",db.all("SELECT version_id,original_name,size_bytes,sha256 FROM contract_files WHERE contract_id=? ORDER BY version_id DESC",cid),"reports",reports,"review_requests",db.all("SELECT id,version_id,status,error_code,attempt_count,queued_at,started_at,finished_at,report_id FROM review_requests WHERE contract_id=? AND task_kind='REVIEW' ORDER BY id DESC",cid),"ai_analyses",db.all("SELECT id,version_id,status,error_code,attempt_count,prompt_version,queued_at,finished_at FROM review_requests WHERE contract_id=? AND task_kind='AI_ANALYSIS' ORDER BY id DESC",cid),"tasks",tasks,"task_events",events,"comments",db.all("SELECT cm.*,u.name user_name FROM comments cm JOIN users u ON u.id=cm.user_id WHERE cm.contract_id=? ORDER BY cm.id",cid));
    }
    public Map<String,Object> remove(Map<String,Object>u,long cid) {
        var c=access(u,cid,true,true);if("in_review".equals(c.get("status")))throw new ApiException(409,"请先完成人工复核，再删除合同");
        if(db.count("SELECT COUNT(*) FROM review_requests WHERE contract_id=? AND status IN ('QUEUED','RUNNING','UNCERTAIN')",cid)>0)throw new ApiException(409,"审查排队、进行中或待核对，暂时不能删除合同");
        deletionJournal.record((String)c.get("recovery_id"),"manual");
        db.update("DELETE FROM contracts WHERE id=?",cid);db.audit(num(u.get("id")),"删除合同及关联数据",cid);return ok();
    }
    public Map<String,Object> purgeExpired(Map<String,Object>u) {
        if(!pilot.enabled()||!"admin".equals(u.get("role")))throw new ApiException(403,"FORBIDDEN","仅试点管理员可清理到期合同");
        var rows=db.all("SELECT id,recovery_id FROM contracts WHERE client_id=? AND retention_until<UTC_DATE() ORDER BY id LIMIT 100 FOR UPDATE",pilot.configuredClientId());
        for(var row:rows) {
            long cid=num(row.get("id"));
            deletionJournal.record((String)row.get("recovery_id"),"retention");
            db.update("DELETE FROM contracts WHERE id=? AND client_id=? AND retention_until<UTC_DATE()",cid,pilot.configuredClientId());
            db.audit(num(u.get("id")),"到期删除合同及关联数据",cid);
        }
        return Map.of("deleted",rows.size(),"remaining",db.count("SELECT COUNT(*) FROM contracts WHERE client_id=? AND retention_until<UTC_DATE()",pilot.configuredClientId()));
    }
    public Map<String,Object> archive(Map<String,Object>u,long cid,Map<String,Object>d) {
        var c=access(u,cid,true,true);String status=choice(d,"status","archived","draft");
        if("in_review".equals(c.get("status")))throw new ApiException(409,"先完成人工复核，才能归档");
        if(status.equals("draft")&&!"archived".equals(c.get("status")))throw new ApiException(409,"只有归档合同可以恢复为草稿");
        db.update("UPDATE contracts SET status=?,updated_at=? WHERE id=?",status,Db.now(),cid);db.audit(num(u.get("id")),status.equals("archived")?"归档合同":"恢复合同",cid);return ok();
    }
    public Map<String,Object> action(Map<String,Object>u,long cid,String action,Map<String,Object>d) {
        var c=access(u,cid,!action.equals("comments"),true);long uid=num(u.get("id"));
        if(action.equals("comments")) {
            db.insert("INSERT INTO comments(contract_id,user_id,content,created_at) VALUES(?,?,?,?)",cid,uid,text(d,"content",1000,true),Db.now());
            if(num(c.get("owner_id"))!=uid)db.notify(num(c.get("owner_id")),cid,"合同收到新的协作评论");db.audit(uid,"新增合同评论",cid);return ok();
        }
        if("archived".equals(c.get("status")))throw new ApiException(409,"请先恢复归档合同");
        var v=db.one("SELECT * FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",cid);
        switch(action) {
            case "versions": {
                editable(c);if(num(v.get("number"))>=50)throw new ApiException(409,"演示最多保留50个版本");
                String body=review.content(d);if(body.equals(v.get("content")))throw new ApiException(409,"正文没有变化，无需创建版本");
                db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,?,?,?,?)",cid,num(v.get("number"))+1,body,text(d,"note",300,false),Db.now());
                db.update("UPDATE contracts SET status='draft',updated_at=? WHERE id=?",Db.now(),cid);db.audit(uid,"新增合同版本",cid);return ok();
            }
            case "tasks": {
                if(!Set.of("draft","reviewed","changes_requested").contains(c.get("status")))throw new ApiException(409,"此版本已提交或完成复核；需要修改时请创建新版本");
                long assignee=id(d.get("assignee_id"));if(db.one("SELECT id FROM users WHERE id=? AND active=1 AND role IN ('admin','reviewer') FOR UPDATE",assignee)==null)throw new ApiException(400,"请选择启用的管理员或复核员");
                String due=text(d,"due_date",10,true);try{if(!due.matches("\\d{4}-\\d{2}-\\d{2}")||LocalDate.parse(due).isBefore(LocalDate.now(ZoneId.of("Asia/Shanghai"))))throw new IllegalArgumentException();}catch(Exception e){throw new ApiException(400,"截止日期必须是今天或未来的有效日期");}
                if(db.count("SELECT COUNT(*) FROM tasks WHERE version_id=? AND status<>'cancelled'",v.get("id"))>0)throw new ApiException(409,"同一版本只能提交一次复核");
                db.insert("INSERT INTO tasks(contract_id,version_id,assignee_id,creator_id,title,due_date,created_at,prior_status) VALUES(?,?,?,?,?,?,?,?)",cid,v.get("id"),assignee,uid,text(d,"title",150,true),due,Db.now(),c.get("status"));
                db.update("UPDATE contracts SET status='in_review',updated_at=? WHERE id=?",Db.now(),cid);db.notify(assignee,cid,"你收到一项新的人工复核任务");db.audit(uid,"提交人工复核",cid);return ok();
            }
            default: throw new ApiException(404,"接口不存在");
        }
    }
    /** Contract -> task -> user locking order also used by completion and sharing. */
    public Map<String,Object> manageTask(Map<String,Object>u,long tid,String action,Map<String,Object>d) {
        var hint=db.one("SELECT contract_id FROM tasks WHERE id=?",tid);
        if(hint==null)throw new ApiException(404,"任务不存在或无权访问");
        long cid=num(hint.get("contract_id"));var c=access(u,cid,true,true);
        var task=db.one("SELECT * FROM tasks WHERE id=? FOR UPDATE",tid);
        if(task==null || !"pending".equals(task.get("status")))throw new ApiException(409,"只能管理待处理任务");
        if(!"in_review".equals(c.get("status")))throw new ApiException(409,"合同状态已变化");
        String reason=text(d,"reason",500,true);long actor=num(u.get("id"));
        if("cancel".equals(action)) {
            if(!Set.of("draft","reviewed","changes_requested").contains(task.get("prior_status")))
                throw new ApiException(409,"历史任务缺少可信的提交前状态，请先核对后再取消");
            db.update("UPDATE tasks SET status='cancelled',decision=?,completed_at=? WHERE id=?",reason,Db.now(),tid);
            db.update("UPDATE contracts SET status=?,updated_at=? WHERE id=?",task.get("prior_status"),Db.now(),cid);
            db.notify(num(task.get("assignee_id")),cid,"人工复核任务已取消");
            db.audit(actor,"取消复核任务",tid);
        } else {
            long next=id(d.get("assignee_id"));
            if(next==num(task.get("assignee_id")))throw new ApiException(409,"请选择不同的复核负责人");
            if(db.one("SELECT id FROM users WHERE id=? AND active=1 AND role IN ('admin','reviewer') FOR UPDATE",next)==null)throw new ApiException(400,"请选择启用的复核员或管理员");
            db.update("UPDATE tasks SET assignee_id=? WHERE id=?",next,tid);
            db.notify(num(task.get("assignee_id")),cid,"人工复核任务已转派");db.notify(next,cid,"你收到转派的人工复核任务");
            db.audit(actor,"转派复核任务",tid+":"+task.get("assignee_id")+":"+next);
        }
        // Reason stays in the authorized task history, never in generic logs.
        db.update("INSERT INTO task_events(task_id,actor_id,action,reason,created_at) VALUES(?,?,?,?,?)",tid,actor,action,reason,Db.now());
        return ok();
    }
    public Map<String,Object> grantMembers(Map<String,Object>u,long cid,Map<String,Object>d) {
        access(u,cid,true,true);
        if(!(d.get("usernames") instanceof List<?> names)||names.isEmpty()||names.size()>20)throw new ApiException(400,"每次批量授权 1–20 个账号");
        Set<String> unique=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(Object value:names){if(!(value instanceof String name)||name.strip().isEmpty()||!unique.add(name.strip()))throw new ApiException(400,"账号须为非空字符串且不可重复（忽略大小写）");}
        for(String name:unique){var data=new HashMap<>(d);data.put("username",name);grantMember(u,cid,data);}
        return Map.of("ok",true,"granted",unique.size());
    }
    public Map<String,Object> processTask(Map<String,Object>u,long tid,Map<String,Object>d) {
        var hint=db.one("SELECT contract_id FROM tasks WHERE id=?",tid);if(hint==null)throw new ApiException(404,"任务不存在或无权处理");
        long cid=num(hint.get("contract_id"));var c=access(u,cid,false,true);
        var task=db.one("SELECT * FROM tasks WHERE id=? FOR UPDATE",tid);
        long uid=num(u.get("id"));if(task==null||(!"admin".equals(u.get("role"))&&num(task.get("assignee_id"))!=uid))throw new ApiException(404,"任务不存在或无权处理");
        if(!"pending".equals(task.get("status")))throw new ApiException(409,"这项任务已经处理，请刷新页面");
        var latest=db.one("SELECT id FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",cid);
        if(!"in_review".equals(c.get("status"))||num(latest.get("id"))!=num(task.get("version_id")))throw new ApiException(409,"合同状态或版本已变化");
        String status=choice(d,"status","approved","changes_requested"),decision=text(d,"decision",1000,true);
        db.update("UPDATE tasks SET status=?,decision=?,completed_at=? WHERE id=?",status,decision,Db.now(),tid);db.update("UPDATE contracts SET status=?,updated_at=? WHERE id=?",status,Db.now(),cid);
        db.notify(num(task.get("creator_id")),cid,"人工复核完成："+(status.equals("approved")?"通过":"需修改"));if(num(c.get("owner_id"))!=num(task.get("creator_id")))db.notify(num(c.get("owner_id")),cid,"合同人工复核结果已更新");
        db.audit(uid,"处理人工复核任务",tid);return ok();
    }
    public Map<String,Object> export(Map<String,Object>u,long rid,String format) {
        var r=db.one("SELECT r.*,v.content,v.number FROM reports r JOIN versions v ON v.id=r.version_id WHERE r.id=?",rid);if(r==null)throw new ApiException(404,"报告不存在");
        var c=access(u,num(r.get("contract_id")),false,false);var checks=review.parse((String)r.get("output")).path("checks");
        String source="mock".equals(r.get("mode"))?"虚构样例模拟":("deepseek".equals(r.get("provider"))?"DeepSeek AI辅助分析":"AI兼容接口辅助分析");
        String notice=("mock".equals(r.get("mode"))?source:source+"（模型输出，可能存在错误）")+"；仅五项检查；非法律意见；建议人工复核";
        var p=new LinkedHashMap<String,Object>();
        p.put("title",c.get("title"));p.put("version",r.get("number"));p.put("notice",notice);p.put("checks",checks);
        p.put("paragraphs",((String)r.get("content")).split("\n"));
        for(String key:List.of("mode","sample_id","created_at","provider","model_name","prompt_version","policy_version","input_hash","validation_status","approval_reference","approval_sha256"))p.put(key,r.get(key));
        String body=review.json(p),type="application/json; charset=utf-8",ext="json";
        if("md".equals(format)) {
            var b=new StringBuilder("# "+c.get("title")+"\n\n"+notice+"\n版本：V"+r.get("number")+" | 模式："+r.get("mode")+" | 供应商："+r.get("provider")+" | 模型："+r.get("model_name")+" | 提示词："+r.get("prompt_version")+" | 规则："+r.get("policy_version")+"\n\n");
            if(r.get("approval_reference")!=null)b.append("外发批准：").append(r.get("approval_reference")).append(" | 摘要：").append(r.get("approval_sha256")).append("\n\n");
            for(var check:checks)b.append("## ").append(review.ruleNames.get(check.path("rule_code").asText())).append("\n状态：").append(check.path("outcome").asText()).append("\n说明：").append(check.path("reason").asText()).append("\n建议：").append(check.path("suggestion").asText("请人工核对")).append("\n证据：").append(check.path("evidence_text").asText("无定位证据")).append("\n\n");
            body=b.toString();type="text/markdown; charset=utf-8";ext="md";
        }
        return Map.of("_download",body,"_type",type,"_filename","report-"+rid+"."+ext);
    }
    public Map<String,Object> exportVersion(Map<String,Object>u,long cid,long vid,String format) {
        var c=access(u,cid,false,false);
        var v=db.one("SELECT number,content FROM versions WHERE id=? AND contract_id=?",vid,cid);
        if(v==null)throw new ApiException(404,"NOT_FOUND","合同版本不存在或无权访问");
        var decisions=db.all("SELECT t.status,t.decision,t.completed_at,u.name reviewer FROM tasks t JOIN users u ON u.id=t.assignee_id WHERE t.version_id=? AND t.contract_id=? ORDER BY t.id",vid,cid);
        var payload=new LinkedHashMap<String,Object>();
        payload.put("title",c.get("title"));payload.put("client_id",c.get("client_id"));payload.put("version",v.get("number"));
        payload.put("content",v.get("content"));payload.put("human_reviews",decisions);payload.put("notice","人工流程记录，不含模型审查结论或法律意见");
        String body=review.json(payload),type="application/json; charset=utf-8",ext="json";
        if("md".equals(format)) {
            var markdown=new StringBuilder("# "+c.get("title")+"\n\n版本：V"+v.get("number")+" | 客户标识："+c.get("client_id")+"\n\n"+payload.get("notice")+"\n\n## 合同正文\n\n"+v.get("content")+"\n\n## 人工复核\n\n");
            for(var decision:decisions)markdown.append("- ").append(decision.get("status")).append(" · ").append(decision.get("reviewer")).append(" · ").append(decision.get("decision")).append("\n");
            body=markdown.toString();type="text/markdown; charset=utf-8";ext="md";
        }
        db.audit(num(u.get("id")),"导出合同版本与人工复核",cid+":"+vid);
        return Map.of("_download",body,"_type",type,"_filename","contract-v"+vid+"."+ext);
    }
}
