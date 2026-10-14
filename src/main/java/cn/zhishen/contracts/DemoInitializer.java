package cn.zhishen.contracts;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import static cn.zhishen.contracts.Values.*;

@Component
@ConditionalOnProperty(name="app.demo.enabled",havingValue="true")
public class DemoInitializer implements CommandLineRunner {
    private final Db db;private final ReviewService review;private final String password;
    public DemoInitializer(Db db,ReviewService review,@Value("${app.demo.password}")String password){this.db=db;this.review=review;this.password=password;}
    @Override @Transactional
    public void run(String...args) {
        strongPassword(password);
        if(db.count("SELECT COUNT(*) FROM users")>0)return;
        String[][] users={{"admin","林知 · 管理员","admin"},{"demo","陈予 · 项目负责人","member"},{"reviewer","许宁 · 复核员","reviewer"}};
        long[] ids=new long[3];for(int i=0;i<3;i++)ids[i]=db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,?,?)",users[i][0],users[i][1],Values.password(password),users[i][2],Db.now());
        long p1=db.insert("INSERT INTO projects(owner_id,name,description,created_at) VALUES(?,?,?,?)",ids[1],"品牌官网升级","虚构项目 · 官网设计与开发服务",Db.now());
        long p2=db.insert("INSERT INTO projects(owner_id,name,description,created_at) VALUES(?,?,?,?)",ids[1],"产品体验优化","虚构项目 · 交互与视觉优化",Db.now());
        String[][] cs={{"品牌官网设计开发服务协议","A","示例星河设计工作室"},{"产品交互优化服务协议","F","示例见山科技"},{"视觉资产制作协议","D","示例留白创意"},{"网站验收补充协议","B","示例远境数字"}};
        long first=0,firstVersion=0;
        for(int i=0;i<4;i++) {
            long cid=db.insert("INSERT INTO contracts(owner_id,project_id,title,counterparty,category,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)",ids[1],i==1?p2:p1,cs[i][0],cs[i][2],"网站开发",i==3?"draft":"reviewed",Db.now(),Db.now());
            String body=review.sampleContent(cs[i][1]);long vid=db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,1,?,'虚构演示初稿',?)",cid,body,Db.now());
            if(i!=3)db.insert("INSERT INTO reports(contract_id,version_id,output,sample_id,created_at) VALUES(?,?,?,?,?)",cid,vid,review.json(review.output(body)),cs[i][1],Db.now());
            if(i==0){first=cid;firstVersion=vid;}
            if(i==1){db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,2,?,'补充附件引用，等待复核',?)",cid,review.sampleContent("G"),Db.now());db.update("UPDATE contracts SET status='draft' WHERE id=?",cid);}
        }
        db.insert("INSERT INTO tasks(contract_id,version_id,assignee_id,creator_id,title,due_date,created_at) VALUES(?,?,?,?,?,?,?)",first,firstVersion,ids[2],ids[1],"请复核付款期限与交付约定",LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(3),Db.now());
        db.update("UPDATE contracts SET status='in_review' WHERE id=?",first);db.insert("INSERT INTO comments(contract_id,user_id,content,created_at) VALUES(?,?,?,?)",first,ids[1],"请重点关注尾款支付期限。本条评论为虚构演示数据。",Db.now());
        db.notify(ids[2],first,"你收到一项新的人工复核任务");db.notify(ids[1],first,"品牌官网合同已生成模拟报告");db.audit(ids[0],"初始化虚构演示数据","java-mysql-demo");
    }
}
