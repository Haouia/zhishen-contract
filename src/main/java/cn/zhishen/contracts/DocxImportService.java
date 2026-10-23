package cn.zhishen.contracts;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

@Service
public class DocxImportService {
    public record Source(byte[] bytes,long versionId) {}
    private final AuthService auth;private final ContractService contracts;private final DocxParser parser;private final Db db;private final PilotSettings pilot;
    private final TransactionTemplate tx;
    public DocxImportService(AuthService auth,ContractService contracts,DocxParser parser,Db db,PilotSettings pilot,PlatformTransactionManager manager) {
        this.auth=auth;this.contracts=contracts;this.parser=parser;this.db=db;this.pilot=pilot;this.tx=new TransactionTemplate(manager);
    }
    private String token(HttpServletRequest request) {
        if(request.getCookies()!=null)for(var cookie:request.getCookies())if(cookie.getName().equals("session"))return cookie.getValue();
        return "";
    }
    private Map<String,Object> user(HttpServletRequest request,boolean write) {
        return auth.authorize(token(request),request.getHeader("X-CSRF-Token"),write);
    }
    private void mayCreate(Map<String,Object> user) {
        if("reviewer".equals(user.get("role")))throw new ApiException(403,"复核员不能创建合同");
    }
    private void pilotScope(String clientId,String category,String authorizationReference) {
        if(!pilot.enabled())return;
        var input=new HashMap<String,Object>();input.put("client_id",clientId);
        input.put("category",category);input.put("authorization_reference",authorizationReference);
        pilot.clientId(input);pilot.category(input);pilot.authorizationReference(input);
    }
    private long latest(long contractId) {
        var row=db.one("SELECT id FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",contractId);
        return row==null?0:num(row.get("id"));
    }
    private void mayAddVersion(Map<String,Object> user,long contractId,long baseVersionId) {
        var contract=contracts.access(user,contractId,true,true);
        if(Set.of("archived","in_review").contains(contract.get("status")))throw new ApiException(409,"复核中或归档合同不能修改");
        if(latest(contractId)!=baseVersionId)throw new ApiException(409,"VERSION_CHANGED","合同版本已变化，请刷新后重新预览");
    }
    private byte[] bytes(MultipartFile file) {
        if(file==null)throw new ApiException(400,"请选取 DOCX 文件");
        if(file.getSize()>2097152)throw new ApiException(413,"FILE_TOO_LARGE","DOCX 文件必须在 2 MiB 以内");
        try{return file.getBytes();}catch(IOException e){throw new ApiException(400,"DOCX_READ_FAILED","读取 DOCX 失败");}
    }
    private DocxParser.Parsed parse(MultipartFile file) {
        return parser.parse(bytes(file),file.getOriginalFilename(),file.getContentType());
    }
    private void matchPreview(DocxParser.Parsed parsed,String expectedSha) {
        if(expectedSha==null||!parsed.sha256().equals(expectedSha))
            throw new ApiException(409,"FILE_CHANGED","所选 DOCX 与预览时不同，请重新预览");
    }
    private void save(DocxParser.Parsed parsed,long contractId,long versionId,long uploaderId) {
        db.update("INSERT INTO contract_files(version_id,contract_id,uploader_id,original_name,size_bytes,sha256,content,created_at) VALUES(?,?,?,?,?,?,?,?)",
                versionId,contractId,uploaderId,parsed.name(),parsed.bytes().length,parsed.sha256(),parsed.bytes(),Db.now());
    }
    public Map<String,Object> preview(HttpServletRequest request,MultipartFile file,Long contractId,
                                      String clientId,String category,String authorizationReference) {
        long base=tx.execute(status->{var u=user(request,true);
            if(contractId==null){mayCreate(u);pilotScope(clientId,category,authorizationReference);return 0L;}
            long cid=id(contractId);var c=contracts.access(u,cid,true,true);
            if(Set.of("archived","in_review").contains(c.get("status")))throw new ApiException(409,"复核中或归档合同不能修改");
            return latest(cid);
        });
        var parsed=parse(file);
        return Map.of("content",parsed.content(),"sha256",parsed.sha256(),"filename",parsed.name(),
                "size_bytes",parsed.bytes().length,"base_version_id",base);
    }
    public Map<String,Object> create(HttpServletRequest request,MultipartFile file,String sha,String title,
                                     String counterparty,String category,String clientId,String authorizationReference,Long projectId) {
        tx.executeWithoutResult(status->{mayCreate(user(request,true));pilotScope(clientId,category,authorizationReference);});
        var parsed=parse(file);matchPreview(parsed,sha);
        return tx.execute(status->{var u=user(request,true);mayCreate(u);
            var data=new HashMap<String,Object>();data.put("title",title);data.put("counterparty",counterparty);
            data.put("category",category);data.put("client_id",clientId);data.put("project_id",projectId);data.put("content",parsed.content());
            if(authorizationReference!=null)data.put("authorization_reference",authorizationReference);
            var created=contracts.create(u,data,"docx");long cid=num(created.get("id"));
            save(parsed,cid,latest(cid),num(u.get("id")));return created;
        });
    }
    public Map<String,Object> addVersion(HttpServletRequest request,long contractId,long baseVersionId,
                                         MultipartFile file,String sha,String note) {
        id(contractId);id(baseVersionId);
        tx.executeWithoutResult(status->mayAddVersion(user(request,true),contractId,baseVersionId));
        var parsed=parse(file);matchPreview(parsed,sha);
        return tx.execute(status->{var u=user(request,true);mayAddVersion(u,contractId,baseVersionId);
            var result=contracts.action(u,contractId,"versions",Map.of("content",parsed.content(),"note",note==null?"":note));
            save(parsed,contractId,latest(contractId),num(u.get("id")));return result;
        });
    }
    public Source source(HttpServletRequest request,long contractId,long versionId) {
        id(contractId);id(versionId);
        return tx.execute(status->{var u=user(request,false);contracts.access(u,contractId,false,true);
            var row=db.one("SELECT content FROM contract_files WHERE contract_id=? AND version_id=?",contractId,versionId);
            if(row==null)throw new ApiException(404,"NOT_FOUND","DOCX 原件不存在或无权访问");
            return new Source((byte[])row.get("content"),versionId);
        });
    }
}
