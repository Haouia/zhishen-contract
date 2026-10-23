package cn.zhishen.contracts;

import org.springframework.stereotype.Service;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

/** Database pagination: predicates are applied before count and LIMIT, never in the browser. */
@Service
public class CatalogService {
    private final Db db; private final ContractService contracts;
    public CatalogService(Db db,ContractService contracts){this.db=db;this.contracts=contracts;}
    private int integer(Map<String,Object>d,String key,int fallback,int max){
        String value=text(d,key,10,false);if(value.isEmpty())return fallback;
        try {if(!value.matches("[1-9][0-9]*"))throw new IllegalArgumentException();int n=Integer.parseInt(value);if(n>max)throw new IllegalArgumentException();return n;}
        catch(Exception e){throw new ApiException(400,key+" 超出范围");}
    }
    public Map<String,Object> list(Map<String,Object>u,String type,Map<String,Object>d){
        int page=integer(d,"page",1,10000),size=integer(d,"size",8,50);
        long uid=num(u.get("id"));boolean admin="admin".equals(u.get("role"));
        List<Object> args=new ArrayList<>();String where=admin?ContractService.activeScope():ContractService.readScope();
        if(!admin)args.addAll(List.of(uid,uid,uid));
        String from="contracts c LEFT JOIN projects p ON p.id=c.project_id",select="c.*,(SELECT COUNT(*) FROM versions WHERE contract_id=c.id) version_count,p.name project_name";
        String title="c.title",date="c.updated_at",created="c.created_at",status="c.status";
        if(type.equals("tasks")){
            from="tasks t JOIN contracts c ON c.id=t.contract_id JOIN users u ON u.id=t.assignee_id LEFT JOIN projects p ON p.id=c.project_id";
            select="t.*,c.title contract_title,c.owner_id,u.name assignee_name";title="t.title";date="t.created_at";created=date;status="t.status";
            if(!admin){where+=" AND (t.assignee_id=? OR t.creator_id=? OR c.owner_id=?)";args.addAll(List.of(uid,uid,uid));}
        }else if(type.equals("reports")){
            from="reports r JOIN contracts c ON c.id=r.contract_id JOIN versions v ON v.id=r.version_id LEFT JOIN projects p ON p.id=c.project_id";
            select="r.*,c.title contract_title,v.number version_number";date="r.created_at";created=date;status="r.mode";
        }
        String mine=text(d,"mine",16,false);
        if(!mine.isEmpty()){
            if(!type.equals("contracts"))throw new ApiException(400,"仅合同列表支持个人筛选");
            choice(d,"mine","owned","reviewed");
            where+=mine.equals("owned")?" AND c.owner_id=?":" AND EXISTS(SELECT 1 FROM tasks mt WHERE mt.contract_id=c.id AND mt.assignee_id=? AND mt.status IN ('approved','changes_requested') AND mt.completed_at IS NOT NULL)";
            args.add(uid);
        }
        String query=text(d,"q",80,false);
        if(!query.isEmpty()){
            String pattern="%"+query.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            where+=" AND ("+title+" LIKE ? ESCAPE '!' OR c.counterparty LIKE ? ESCAPE '!' OR p.name LIKE ? ESCAPE '!'";
            args.addAll(List.of(pattern,pattern,pattern));
            if(type.equals("tasks")){where+=" OR c.title LIKE ? ESCAPE '!'";args.add(pattern);}
            where+=")";
        }
        String filter=text(d,"status",24,false);
        if(!filter.isEmpty()){
            String[] allowed=type.equals("tasks")?new String[]{"pending","approved","changes_requested","cancelled"}:type.equals("reports")?new String[]{"mock","http"}:new String[]{"draft","reviewed","in_review","approved","changes_requested","archived"};
            choice(d,"status",allowed);where+=" AND "+status+"=?";args.add(filter);
        }
        String project=text(d,"project_id",20,false);
        if(!project.isEmpty()){if(!project.matches("[1-9][0-9]{0,17}"))throw new ApiException(400,"项目编号无效");where+=" AND c.project_id=?";args.add(Long.parseLong(project));}
        String sort=text(d,"sort",20,false),direction=text(d,"direction",4,false);
        String column=switch(sort){case "","updated"->date;case "created"->created;case "title"->title;case "due"->{if(!type.equals("tasks"))throw new ApiException(400,"仅任务支持截止日期排序");yield "t.due_date";}default->throw new ApiException(400,"排序字段不支持");};
        if(direction.isEmpty())direction="desc";if(!Set.of("asc","desc").contains(direction))throw new ApiException(400,"排序方向无效");
        long total=db.count("SELECT COUNT(*) FROM "+from+" WHERE "+where,args.toArray());
        int pages=(int)Math.max(1,(total+size-1)/size);page=Math.min(page,pages);
        args.add(size);args.add((page-1)*size);
        String alias=type.equals("tasks")?"t":type.equals("reports")?"r":"c";
        var rows=db.all("SELECT "+select+" FROM "+from+" WHERE "+where+" ORDER BY "+column+" "+direction+","+alias+".id "+direction+" LIMIT ? OFFSET ?",args.toArray());
        if(type.equals("reports"))contracts.parseReports(rows);
        return Map.of("items",rows,"total",total,"page",page,"size",size,"pages",pages);
    }
}
