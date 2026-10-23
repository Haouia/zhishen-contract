package cn.zhishen.contracts;

import org.springframework.stereotype.Service;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

@Service
public class WorkspaceService {
    private final Db db;private final ReviewService review;private final ContractService contracts;
    public WorkspaceService(Db db,ReviewService review,ContractService contracts){this.db=db;this.review=review;this.contracts=contracts;}
    public Map<String,Object> bootstrap(Map<String,Object>u) {
        long uid=num(u.get("id"));boolean admin="admin".equals(u.get("role"));
        String scope=admin?ContractService.activeScope():ContractService.readScope();
        Object[] args=admin?new Object[]{}:new Object[]{uid,uid,uid};
        var cs=db.all("SELECT c.*,u.name owner_name,p.name project_name,(SELECT COUNT(*) FROM versions WHERE contract_id=c.id) version_count,(SELECT id FROM versions WHERE contract_id=c.id ORDER BY number DESC LIMIT 1) latest_version_id,(SELECT id FROM reports WHERE version_id=(SELECT id FROM versions WHERE contract_id=c.id ORDER BY number DESC LIMIT 1)) report_id FROM contracts c JOIN users u ON u.id=c.owner_id LEFT JOIN projects p ON p.id=c.project_id WHERE "+scope+" ORDER BY c.updated_at DESC,c.id DESC LIMIT 100",args);
        String ts=admin?ContractService.activeScope():"(t.assignee_id=? OR t.creator_id=? OR c.owner_id=?) AND "+scope;
        var tasks=db.all("SELECT t.*,c.title contract_title,u.name assignee_name FROM tasks t JOIN contracts c ON c.id=t.contract_id JOIN users u ON u.id=t.assignee_id WHERE "+ts+" ORDER BY t.id DESC LIMIT 100",admin?new Object[]{}:new Object[]{uid,uid,uid,uid,uid,uid});
        var projects=db.all("SELECT p.*,(SELECT COUNT(*) FROM contracts c WHERE c.project_id=p.id AND "+ContractService.activeScope()+" AND (c.owner_id=? OR ?='admin')) contract_count FROM projects p WHERE p.owner_id=? OR ?='admin' ORDER BY id DESC LIMIT 100",uid,u.get("role"),uid,u.get("role"));
        var reports=db.all("SELECT r.*,c.title contract_title,v.number version_number FROM reports r JOIN contracts c ON c.id=r.contract_id JOIN versions v ON v.id=r.version_id WHERE "+scope+" ORDER BY r.id DESC LIMIT 100",args);contracts.parseReports(reports);
        Set<String> favorites=new HashSet<>();db.all("SELECT sample_id FROM favorites WHERE user_id=?",uid).forEach(r->favorites.add((String)r.get("sample_id")));
        Map<String,Object> result=new LinkedHashMap<>();result.put("user",publicUser(u));result.put("totals",Map.of(
            "contracts",db.count("SELECT COUNT(*) FROM contracts c WHERE "+scope,args),
            "reviewed",db.count("SELECT COUNT(*) FROM contracts c WHERE "+scope+" AND EXISTS(SELECT 1 FROM reports r WHERE r.version_id=(SELECT id FROM versions WHERE contract_id=c.id ORDER BY number DESC LIMIT 1))",args),
            "pending",db.count("SELECT COUNT(*) FROM tasks t JOIN contracts c ON c.id=t.contract_id WHERE "+ts+" AND t.status='pending'",admin?new Object[]{}:new Object[]{uid,uid,uid,uid,uid,uid}),
            "projects",db.count("SELECT COUNT(*) FROM projects WHERE owner_id=? OR ?='admin'",uid,u.get("role"))));result.put("contracts",cs);result.put("projects",projects);result.put("tasks",tasks);result.put("reports",reports);
        result.put("users",db.all("SELECT id,name,role FROM users WHERE active=1 AND (role IN ('admin','reviewer') OR id=?)",uid));
        result.put("notifications",db.all("SELECT n.* FROM notifications n LEFT JOIN contracts c ON c.id=n.contract_id WHERE n.user_id=? AND (n.contract_id IS NULL OR "+scope+") ORDER BY n.id DESC LIMIT 100",admin?new Object[]{uid}:new Object[]{uid,uid,uid,uid}));result.put("templates",review.templates(favorites));result.put("rule_names",review.ruleNames);return result;
    }
    public Map<String,Object> createProject(Map<String,Object>u,Map<String,Object>d) {
        if("reviewer".equals(u.get("role")))throw new ApiException(403,"复核员不能创建项目");long uid=num(u.get("id"));
        long pid=db.insert("INSERT INTO projects(owner_id,name,description,created_at) VALUES(?,?,?,?)",uid,text(d,"name",80,true),text(d,"description",500,false),Db.now());db.audit(uid,"创建项目",pid);return Map.of("id",pid);
    }
    public Map<String,Object> project(Map<String,Object>u,long pid,Map<String,Object>d,boolean delete) {
        long uid=num(u.get("id"));if(db.one("SELECT id FROM projects WHERE id=? AND (owner_id=? OR ?='admin') FOR UPDATE",pid,uid,u.get("role"))==null)throw new ApiException(404,"项目不存在或无权访问");
        if(delete) {if(db.count("SELECT COUNT(*) FROM contracts WHERE project_id=?",pid)>0)throw new ApiException(409,"项目仍有关联合同，请先解除关联");db.update("DELETE FROM projects WHERE id=?",pid);}
        else db.update("UPDATE projects SET name=?,description=? WHERE id=?",text(d,"name",80,true),text(d,"description",500,false),pid);
        db.audit(uid,delete?"删除空项目":"编辑项目",pid);return ok();
    }
    public Map<String,Object> favorites(Map<String,Object>u,Map<String,Object>d) {
        String sid=choice(d,"sample_id","A","B","C","D","E","F","G","H");boolean favorite=bool(d,"favorite");
        if(favorite)db.update("INSERT INTO favorites(user_id,sample_id) VALUES(?,?) ON DUPLICATE KEY UPDATE sample_id=VALUES(sample_id)",u.get("id"),sid);
        else db.update("DELETE FROM favorites WHERE user_id=? AND sample_id=?",u.get("id"),sid);return ok();
    }
    public Map<String,Object> profile(Map<String,Object>u,Map<String,Object>d) {
        long uid=num(u.get("id"));db.update("UPDATE users SET name=? WHERE id=?",text(d,"name",50,true),uid);db.audit(uid,"修改个人资料",uid);return ok();
    }
    public Map<String,Object> readMessages(Map<String,Object>u) {db.update("UPDATE notifications SET is_read=1 WHERE user_id=?",u.get("id"));return ok();}
    public void admin(Map<String,Object>u) {if(!"admin".equals(u.get("role")))throw new ApiException(403,"FORBIDDEN","需要管理员权限");}
    public Map<String,Object> users(Map<String,Object>u) {admin(u);return Map.of("users",db.all("SELECT u.id,u.username,u.name,u.role,u.active,u.credential_reset_required,u.created_at,i.expires_at invitation_expires_at,CASE WHEN i.user_id IS NULL THEN 'none' WHEN i.consumed_at IS NOT NULL THEN 'consumed' WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.expires_at<=UTC_TIMESTAMP() THEN 'expired' ELSE 'pending' END invitation_status FROM users u LEFT JOIN user_invitations i ON i.user_id=u.id ORDER BY u.id"));}
    public Map<String,Object> createUser(Map<String,Object>u,Map<String,Object>d) {
        admin(u);String username=text(d,"username",40,true),password=text(d,"password",128,true);
        if(!username.matches("[a-zA-Z0-9_-]{3,40}"))throw new ApiException(400,"账号需为3–40位字母、数字、下划线或连字符");strongPassword(password);
        if(db.count("SELECT COUNT(*) FROM users WHERE username=?",username)>0)throw new ApiException(409,"账号已存在");
        long target=db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,?,?)",username,text(d,"name",50,true),Values.password(password),choice(d,"role","member","reviewer","admin"),Db.now());db.audit(num(u.get("id")),"新增成员",target);return Map.of("id",target);
    }
    public Map<String,Object> toggleUser(Map<String,Object>u,long target,Map<String,Object>d) {
        admin(u);boolean active=bool(d,"active");if(target==num(u.get("id")))throw new ApiException(409,"不能停用自己的账号");
        var member=db.one("SELECT id,credential_reset_required FROM users WHERE id=? FOR UPDATE",target);
        if(member==null)throw new ApiException(404,"成员不存在");
        if(active&&num(member.get("credential_reset_required"))!=0)throw new ApiException(409,"待激活账户须先领取一次性邀请并自行设置密码");
        if(!active&&db.count("SELECT COUNT(*) FROM tasks WHERE assignee_id=? AND status='pending'",target)>0)throw new ApiException(409,"成员还有待处理任务，请先完成复核");
        db.update("UPDATE users SET active=? WHERE id=?",active?1:0,target);db.update("DELETE FROM sessions WHERE user_id=?",target);
        if(!active)db.update("UPDATE user_invitations SET revoked_at=UTC_TIMESTAMP() WHERE user_id=? AND consumed_at IS NULL AND revoked_at IS NULL",target);
        db.audit(num(u.get("id")),active?"启用成员":"停用成员",target);return ok();
    }
    public Map<String,Object> resetPassword(Map<String,Object>u,long target,Map<String,Object>d) {
        admin(u);if(target==num(u.get("id")))throw new ApiException(409,"请通过个人设置修改自己的密码");
        var member=db.one("SELECT id,credential_reset_required FROM users WHERE id=? FOR UPDATE",target);
        if(member==null)throw new ApiException(404,"成员不存在");
        if(num(member.get("credential_reset_required"))!=0)throw new ApiException(409,"INVITATION_REQUIRED","待激活账户须重新签发邀请，由成员自行设置密码");
        String password=text(d,"new_password",128,true);strongPassword(password);
        db.update("UPDATE users SET password=?,credential_reset_required=0 WHERE id=?",Values.password(password),target);
        db.update("DELETE FROM sessions WHERE user_id=?",target);
        db.update("UPDATE user_invitations SET revoked_at=UTC_TIMESTAMP() WHERE user_id=? AND consumed_at IS NULL AND revoked_at IS NULL",target);
        db.audit(num(u.get("id")),"重置成员密码并撤销会话",target);
        return ok();
    }
    public Map<String,Object> audit(Map<String,Object>u) {admin(u);return Map.of("audit",db.all("SELECT a.*,u.name user_name FROM audit a LEFT JOIN users u ON u.id=a.user_id ORDER BY a.id DESC LIMIT 200"));}
}
