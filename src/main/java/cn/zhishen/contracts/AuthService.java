package cn.zhishen.contracts;

import java.util.*;
import java.time.Instant;
import org.springframework.stereotype.Service;
import static cn.zhishen.contracts.Values.*;

@Service
public class AuthService {
    private final Db db;
    private final Map<String,Deque<Long>> failures=new HashMap<>();
    public AuthService(Db db){this.db=db;}
    public Map<String,Object> login(Map<String,Object>d) {
        String username=text(d,"username",40,true),password=text(d,"password",128,true);
        long now=Instant.now().getEpochSecond();
        synchronized(failures) {
            failures.values().forEach(q->{while(!q.isEmpty()&&q.peekFirst()<=now-60)q.removeFirst();});
            failures.entrySet().removeIf(e->e.getValue().isEmpty());
            if(failures.size()>=1000 || failures.getOrDefault(username,new ArrayDeque<>()).size()>=5)throw new ApiException(429,"RATE_LIMITED","尝试过于频繁，请一分钟后再试");
            // Record before the expensive hash so parallel failures cannot bypass the limit.
            failures.computeIfAbsent(username,k->new ArrayDeque<>()).addLast(now);
        }
        var user=db.one("SELECT * FROM users WHERE username=? AND active=1 AND credential_reset_required=0 FOR UPDATE",username);
        if(user==null||!checkPassword(password,(String)user.get("password")))throw new ApiException(401,"LOGIN_FAILED","账号或密码不正确");
        synchronized(failures){failures.remove(username);}
        String token=token(),csrf=token();
        db.update("DELETE FROM sessions WHERE expires<=?",now);
        db.update("INSERT INTO sessions(token,user_id,csrf,expires) VALUES(?,?,?,?)",sha(token),user.get("id"),csrf,now+8*3600);
        db.audit(num(user.get("id")),"登录","session");
        return Map.of("user",publicUser(user),"csrf",csrf,"_cookie",token);
    }
    public Map<String,Object> authorize(String token,String csrf,boolean write) {
        if(token==null||token.isBlank())throw new ApiException(401,"UNAUTHENTICATED","请先登录");
        var user=db.one("SELECT u.*,s.csrf FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token=? AND s.expires>? AND u.active=1 AND u.credential_reset_required=0"+(write?" FOR UPDATE":""),sha(token),Instant.now().getEpochSecond());
        if(user==null)throw new ApiException(401,"UNAUTHENTICATED","登录已过期，请重新登录");
        if(write&&!java.security.MessageDigest.isEqual(bytes(String.valueOf(user.get("csrf"))),bytes(csrf==null?"":csrf)))throw new ApiException(403,"CSRF_FAILED","请求校验失败，请刷新页面");
        return user;
    }
    public Map<String,Object> logout(String token) {db.update("DELETE FROM sessions WHERE token=?",sha(token));return Map.of("ok",true,"_cookie","");}
    public Map<String,Object> password(Map<String,Object> user,Map<String,Object>d) {
        String old=text(d,"old_password",128,true),next=text(d,"new_password",128,true);
        if(!checkPassword(old,(String)user.get("password")))throw new ApiException(400,"原密码错误");strongPassword(next);
        long uid=num(user.get("id"));db.update("UPDATE users SET password=? WHERE id=?",Values.password(next),uid);db.update("DELETE FROM sessions WHERE user_id=?",uid);
        db.audit(uid,"修改密码并退出所有会话",uid);return Map.of("ok",true,"_cookie","");
    }
}
