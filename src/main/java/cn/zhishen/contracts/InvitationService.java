package cn.zhishen.contracts;

import java.util.Map;
import org.springframework.stereotype.Service;
import static cn.zhishen.contracts.Values.*;

@Service
public class InvitationService {
    private final Db db;private final PilotSettings pilot;
    public InvitationService(Db db,PilotSettings pilot) {this.db=db;this.pilot=pilot;}
    private void requirePilot() {if(!pilot.enabled())throw new ApiException(403,"INVITATION_UNAVAILABLE","当前环境未启用受邀账户交付");}
    private void admin(Map<String,Object> user) {requirePilot();if(!"admin".equals(user.get("role")))throw new ApiException(403,"FORBIDDEN","需要管理员权限");}
    private ApiException invalid() {return new ApiException(400,"INVITATION_INVALID","邀请无效、已失效或已使用，请联系管理员");}
    public Map<String,Object> create(Map<String,Object> user,Map<String,Object> data) {
        admin(user);
        if(data.containsKey("password"))throw new ApiException(400,"INVITATION_PASSWORD_NOT_ALLOWED","初始密码由受邀成员自行设置");
        String username=text(data,"username",40,true),name=text(data,"name",50,true),role=choice(data,"role","member","reviewer","admin");
        if(!username.matches("[a-zA-Z0-9_-]{3,40}"))throw new ApiException(400,"账号需为3–40位字母、数字、下划线或连字符");
        if(db.count("SELECT COUNT(*) FROM users WHERE username=?",username)>0)throw new ApiException(409,"账号已存在");
        long target=db.insert("INSERT INTO users(username,name,password,role,active,credential_reset_required,created_at) VALUES(?,?,?,?,0,1,?)",username,name,Values.password(token()),role,Db.now());
        db.audit(num(user.get("id")),"新增待激活成员",target);
        return issue(num(user.get("id")),target);
    }
    public Map<String,Object> reissue(Map<String,Object> user,long target) {
        admin(user);
        var account=db.one("SELECT id,active,credential_reset_required FROM users WHERE id=? FOR UPDATE",target);
        if(account==null)throw new ApiException(404,"成员不存在");
        if(num(account.get("active"))!=0||num(account.get("credential_reset_required"))!=1)
            throw new ApiException(409,"仅待激活或恢复待重置的停用账户可重新邀请");
        return issue(num(user.get("id")),target);
    }
    private Map<String,Object> issue(long actor,long target) {
        String secret=token();
        db.update("INSERT INTO user_invitations(user_id,token_hash,issued_by,created_at,expires_at) VALUES(?,?,?,UTC_TIMESTAMP(),DATE_ADD(UTC_TIMESTAMP(),INTERVAL 24 HOUR)) ON DUPLICATE KEY UPDATE token_hash=VALUES(token_hash),issued_by=VALUES(issued_by),created_at=VALUES(created_at),expires_at=VALUES(expires_at),consumed_at=NULL,revoked_at=NULL",target,sha(secret),actor);
        db.update("DELETE FROM sessions WHERE user_id=?",target);
        db.audit(actor,"签发一次性成员邀请",target);
        return Map.of("id",target,"invitation_token",secret,"expires_in_seconds",86400);
    }
    public Map<String,Object> revoke(Map<String,Object> user,long target) {
        admin(user);
        if(db.one("SELECT id FROM users WHERE id=? FOR UPDATE",target)==null)throw new ApiException(404,"成员不存在");
        db.update("UPDATE user_invitations SET revoked_at=UTC_TIMESTAMP() WHERE user_id=? AND consumed_at IS NULL AND revoked_at IS NULL",target);
        db.audit(num(user.get("id")),"撤销成员邀请",target);return ok();
    }
    public Map<String,Object> accept(Map<String,Object> data) {
        requirePilot();String secret=text(data,"token",128,true);
        if(!secret.matches("[A-Za-z0-9_-]{43}"))throw invalid();
        String password=text(data,"new_password",128,true);strongPassword(password);
        String digest=sha(secret);
        var lookup=db.one("SELECT user_id FROM user_invitations WHERE token_hash=?",digest);
        if(lookup==null)throw invalid();long target=num(lookup.get("user_id"));
        // Lock the user before the invitation, matching reissue/reset/disable operations.
        var account=db.one("SELECT id,username,active,credential_reset_required FROM users WHERE id=? FOR UPDATE",target);
        var invitation=db.one("SELECT user_id,consumed_at,revoked_at,expires_at>UTC_TIMESTAMP() usable FROM user_invitations WHERE user_id=? AND token_hash=? FOR UPDATE",target,digest);
        if(account==null||num(account.get("active"))!=0||num(account.get("credential_reset_required"))!=1
                ||invitation==null||invitation.get("consumed_at")!=null||invitation.get("revoked_at")!=null||num(invitation.get("usable"))!=1)throw invalid();
        if(db.update("UPDATE user_invitations SET consumed_at=UTC_TIMESTAMP() WHERE user_id=? AND token_hash=? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>UTC_TIMESTAMP()",target,digest)!=1)throw invalid();
        db.update("UPDATE users SET password=?,active=1,credential_reset_required=0 WHERE id=?",Values.password(password),target);
        db.update("DELETE FROM sessions WHERE user_id=?",target);db.audit(target,"领取一次性邀请并设置密码",target);
        return Map.of("ok",true,"username",account.get("username"));
    }
}
