package cn.zhishen.contracts;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.Map;

@RestController
@RequestMapping("/api/docx")
public class DocxController {
    private static final MediaType DOCX=MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    private final DocxImportService service;
    public DocxController(DocxImportService service){this.service=service;}
    @PostMapping(value="/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> preview(HttpServletRequest request,@RequestPart("file")MultipartFile file,
                                      @RequestParam(value="contract_id",required=false)Long contractId,
                                      @RequestParam(value="client_id",required=false)String clientId,
                                      @RequestParam(value="category",required=false)String category,
                                      @RequestParam(value="authorization_reference",required=false)String authorizationReference) {
        return service.preview(request,file,contractId,clientId,category,authorizationReference);
    }
    @PostMapping(value="/contracts",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> create(HttpServletRequest request,@RequestPart("file")MultipartFile file,
                                     @RequestParam("sha256")String sha,@RequestParam("title")String title,
                                     @RequestParam(value="counterparty",defaultValue="")String counterparty,
                                     @RequestParam("category")String category,
                                     @RequestParam(value="client_id",required=false)String clientId,
                                     @RequestParam(value="authorization_reference",required=false)String authorizationReference,
                                     @RequestParam(value="project_id",required=false)Long projectId) {
        return service.create(request,file,sha,title,counterparty,category,clientId,authorizationReference,projectId);
    }
    @PostMapping(value="/contracts/{contractId}/versions",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> version(HttpServletRequest request,@PathVariable long contractId,
                                      @RequestPart("file")MultipartFile file,@RequestParam("sha256")String sha,
                                      @RequestParam("base_version_id")long baseVersionId,
                                      @RequestParam(value="note",defaultValue="")String note) {
        return service.addVersion(request,contractId,baseVersionId,file,sha,note);
    }
    @GetMapping("/contracts/{contractId}/versions/{versionId}/source")
    public ResponseEntity<byte[]> source(HttpServletRequest request,@PathVariable long contractId,@PathVariable long versionId) {
        var source=service.source(request,contractId,versionId);
        return ResponseEntity.ok().contentType(DOCX)
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"contract-v"+versionId+".docx\"")
                .body(source.bytes());
    }
}
