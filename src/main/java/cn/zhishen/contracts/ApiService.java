package cn.zhishen.contracts;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Existing operations use one transaction; review is orchestrated across short transactions. */
@Service
public class ApiService {
    private final AuthService auth;private final WorkspaceService workspace;private final ContractService contracts;
    private final ReviewApplicationService reviews;
    private final ReviewOperations operations;
    private final CatalogService catalog;
    private final ModelCostService costs;
    private final DraftService drafts;
    private final PilotSettings pilot;
    private final InvitationService invitations;
    private final AiAnalysisService analyses;
    private final TransactionTemplate tx;
    public ApiService(AuthService auth,WorkspaceService workspace,ContractService contracts,ReviewApplicationService reviews,ReviewOperations operations,CatalogService catalog,ModelCostService costs,DraftService drafts,PilotSettings pilot,InvitationService invitations,AiAnalysisService analyses,PlatformTransactionManager manager){this.analyses=analyses;this.invitations=invitations;this.pilot=pilot;this.drafts=drafts;this.costs=costs;this.catalog=catalog;this.operations=operations;this.auth=auth;this.workspace=workspace;this.contracts=contracts;this.reviews=reviews;this.tx=new TransactionTemplate(manager);}
    public Map<String,Object> handle(String method,String path,Map<String,Object>d,String token,String csrf,String format) {
        var analysisPath=Pattern.compile("/api/contracts/(\\d+)/ai-analyses").matcher(path);
        if(method.equals("POST")&&analysisPath.matches())return reviews.analyse(parseId(analysisPath.group(1)),d,token,csrf);
        var reviewPath=Pattern.compile("/api/contracts/(\\d+)/review").matcher(path);
        if(method.equals("POST") && reviewPath.matches())
            return reviews.review(parseId(reviewPath.group(1)),d,token,csrf);
        return tx.execute(status->handleInternal(method,path,d,token,csrf,format));
    }
    private Map<String,Object> handleInternal(String method,String path,Map<String,Object>d,String token,String csrf,String format) {
        if(path.equals("/api/site-config")&&method.equals("GET"))return Map.of("pilot_enabled",pilot.enabled(),"client_id",pilot.enabled()?pilot.configuredClientId():"","contract_category",pilot.enabled()?pilot.contractCategory():"");
        if(path.equals("/api/login")&&method.equals("POST"))return auth.login(d);
        if(path.equals("/api/invitations/accept")&&method.equals("POST"))return invitations.accept(d);
        var u=auth.authorize(token,csrf,!method.equals("GET"));
        var analysis=Pattern.compile("/api/ai-analyses/(\\d+)(?:/(preview|adopt))?").matcher(path);
        if(analysis.matches()){
            long id=parseId(analysis.group(1));String action=analysis.group(2);
            if(method.equals("GET")&&action==null)return analyses.detail(u,id);
            if(method.equals("POST")&&action!=null)return analyses.adopt(u,id,d,action.equals("preview"));
        }
        var candidate=Pattern.compile("/api/ai-revisions/([0-9a-f-]{36})/review").matcher(path);
        if(method.equals("POST")&&candidate.matches())return analyses.review(u,candidate.group(1),d);
        String key=method+" "+path;
        switch(key) {
            case "GET /api/me": return Map.of("user",Values.publicUser(u),"csrf",u.get("csrf"));
            case "POST /api/logout": return auth.logout(token);
            case "GET /api/bootstrap": {var result=workspace.bootstrap(u);result.put("review",reviews.publicConfiguration());result.put("pilot",Map.of("enabled",pilot.enabled(),"client_id",pilot.enabled()?pilot.configuredClientId():"","contract_category",pilot.enabled()?pilot.contractCategory():""));return result;}
            case "POST /api/projects": return workspace.createProject(u,d);
            case "POST /api/contracts": return contracts.create(u,d);
            case "POST /api/drafts/preview": {
                if(pilot.enabled())throw new ApiException(403,"DRAFT_DISABLED","试点环境不提供演示草稿");
                return drafts.generate(u,d);
            }
            case "POST /api/favorites": return workspace.favorites(u,d);
            case "POST /api/notifications/read": return workspace.readMessages(u);
            case "PATCH /api/profile": return workspace.profile(u,d);
            case "POST /api/password": return auth.password(u,d);
            case "GET /api/users": return workspace.users(u);
            case "POST /api/users": {
                if(pilot.enabled())throw new ApiException(403,"INVITATION_REQUIRED","试点成员须通过一次性邀请自行设置密码");
                return workspace.createUser(u,d);
            }
            case "POST /api/invitations": return invitations.create(u,d);
            case "POST /api/admin/retention/purge": return contracts.purgeExpired(u);
            case "GET /api/admin/model-costs": return costs.summary(u);
            case "GET /api/admin/model-status": {
                var result=reviews.adminStatus(u); // Authorize before reading any operational metadata.
                result.put("operations",operations.snapshot("async".equals(reviews.publicConfiguration().get("processing"))));
                return result;
            }
            case "GET /api/audit": return workspace.audit(u);
        }
        var billPath=Pattern.compile("/api/admin/model-costs/(\\d+)/reconcile").matcher(path);
        if(method.equals("POST")&&billPath.matches())return costs.reconcile(u,parseId(billPath.group(1)),d);
        var listPath=Pattern.compile("/api/lists/(contracts|tasks|reports)").matcher(path);
        if(method.equals("GET")&&listPath.matches())return catalog.list(u,listPath.group(1),d);
        var manageTask=Pattern.compile("/api/tasks/(\\d+)/(cancel|reassign)").matcher(path);
        if(method.equals("POST")&&manageTask.matches())return contracts.manageTask(u,parseId(manageTask.group(1)),manageTask.group(2),d);
        var bulk=Pattern.compile("/api/contracts/(\\d+)/members/batch").matcher(path);
        if(method.equals("POST")&&bulk.matches())return contracts.grantMembers(u,parseId(bulk.group(1)),d);
        var requestPath=Pattern.compile("/api/review-requests/(\\d+)(?:/(resolve))?").matcher(path);
        if(requestPath.matches()) {
            long id=parseId(requestPath.group(1));
            if(method.equals("GET") && requestPath.group(2)==null) return reviews.requestStatus(u,id);
            if(method.equals("POST") && "resolve".equals(requestPath.group(2))) return reviews.resolveUncertain(u,id,d);
        }
        var member=Pattern.compile("/api/contracts/(\\d+)/members(?:/(\\d+))?").matcher(path);
        if(member.matches()) {
            long cid=parseId(member.group(1));
            if(member.group(2)==null) {
                if(method.equals("GET"))return contracts.members(u,cid);
                if(method.equals("POST"))return contracts.grantMember(u,cid,d);
            } else if(method.equals("DELETE"))return contracts.revokeMember(u,cid,parseId(member.group(2)));
            throw new ApiException(405,"方法不支持");
        }
        var project=Pattern.compile("/api/projects/(\\d+)").matcher(path);
        if(project.matches()&&Set.of("PATCH","DELETE").contains(method))return workspace.project(u,parseId(project.group(1)),d,method.equals("DELETE"));
        var contract=Pattern.compile("/api/contracts/(\\d+)(?:/(metadata|versions|tasks|comments))?").matcher(path);
        if(contract.matches()) {
            long cid=parseId(contract.group(1));String action=contract.group(2);
            if(action==null) return switch(method) {case "GET"->contracts.detail(u,cid);case "DELETE"->contracts.remove(u,cid);case "PATCH"->contracts.archive(u,cid,d);default->throw new ApiException(405,"方法不支持");};
            if(action.equals("metadata")&&method.equals("PATCH"))return contracts.metadata(u,cid,d);
            if(method.equals("POST")&&!action.equals("metadata"))return contracts.action(u,cid,action,d);
        }
        var task=Pattern.compile("/api/tasks/(\\d+)").matcher(path);if(task.matches()&&method.equals("PATCH"))return contracts.processTask(u,parseId(task.group(1)),d);
        var report=Pattern.compile("/api/reports/(\\d+)/export").matcher(path);if(report.matches()&&method.equals("GET"))return contracts.export(u,parseId(report.group(1)),format);
        var manualExport=Pattern.compile("/api/contracts/(\\d+)/versions/(\\d+)/export").matcher(path);
        if(manualExport.matches()&&method.equals("GET"))return contracts.exportVersion(u,parseId(manualExport.group(1)),parseId(manualExport.group(2)),format);
        var resetPassword=Pattern.compile("/api/users/(\\d+)/reset-password").matcher(path);
        if(resetPassword.matches()&&method.equals("POST"))return workspace.resetPassword(u,parseId(resetPassword.group(1)),d);
        var invitation=Pattern.compile("/api/users/(\\d+)/invitation").matcher(path);
        if(invitation.matches()&&method.equals("POST"))return invitations.reissue(u,parseId(invitation.group(1)));
        if(invitation.matches()&&method.equals("DELETE"))return invitations.revoke(u,parseId(invitation.group(1)));
        var user=Pattern.compile("/api/users/(\\d+)").matcher(path);if(user.matches()&&method.equals("PATCH"))return workspace.toggleUser(u,parseId(user.group(1)),d);
        throw new ApiException(404,"NOT_FOUND","接口不存在");
    }
    private long parseId(String s) {try{return Values.id(Long.parseLong(s));}catch(NumberFormatException e){throw new ApiException(400,"编号超出范围");}}
}
