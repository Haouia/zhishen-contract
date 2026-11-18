package com.contractreview.api.rest.contracts;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.service.ApprovalService;
import com.contractreview.service.ContractService;
import com.contractreview.service.ExportService;
import com.contractreview.service.ImportService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 合同业务 API（T2.8）。
 *
 * <p>{@code POST /api/contracts/import}（文件/粘贴）、{@code GET /api/contracts/{id}}、
 * {@code GET /api/contracts/{id}/versions/{vid}}、{@code POST .../confirmations}。</p>
 */
@RestController
@RequestMapping("/api/contracts")
public class ContractController {

    /** 导入请求：文件（filename+dataBase64）或粘贴（text）二选一。 */
    public record ImportRequest(String filename, String dataBase64, String text) {}

    /** 确认请求：CONTENT 不带主体；PARTY 必须带 partyName+partyRole。 */
    public record ConfirmationRequest(String type, String partyName, String partyRole,
            String partyRoleNote, String confirmedBy, String note) {}

    private final ImportService importService;
    private final ContractService contractService;
    private final ApprovalService approvalService;
    private final ExportService exportService;

    public ContractController(ImportService importService, ContractService contractService,
            ApprovalService approvalService, ExportService exportService) {
        this.importService = importService;
        this.contractService = contractService;
        this.approvalService = approvalService;
        this.exportService = exportService;
    }

    /** 导入合同（文件或粘贴）。 */
    @PostMapping("/import")
    public ImportService.ImportResult importContract(@RequestBody ImportRequest request) {
        boolean hasFilename = request.filename() != null && !request.filename().isBlank();
        boolean hasFileData = request.dataBase64() != null && !request.dataBase64().isBlank();
        if (request.text() != null && !request.text().isBlank()) {
            if (hasFilename || hasFileData) {
                throw new IllegalArgumentException("文件和粘贴文本只能提供一种");
            }
            return importService.importFromPaste(request.text());
        }
        if (!hasFilename || !hasFileData) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "必须提供文件（filename+dataBase64）或粘贴文本（text）");
        }
        return importService.importFromFile(request.filename(), request.dataBase64());
    }

    /** 合同详情（头 + 版本列表）。 */
    @GetMapping("/{id}")
    public Map<String, Object> getContract(@PathVariable("id") String contractId) {
        return contractService.getContract(contractId);
    }

    /** 版本详情（版本 + 块 + 确认记录）。 */
    @GetMapping("/{id}/versions/{vid}")
    public Map<String, Object> getVersion(@PathVariable("id") String contractId,
            @PathVariable("vid") String versionId) {
        return contractService.getVersion(contractId, versionId);
    }

    /** 提交版本确认（CONTENT/PARTY，幂等）。 */
    @PostMapping("/{id}/versions/{vid}/confirmations")
    public Map<String, Object> confirm(@PathVariable("id") String contractId,
            @PathVariable("vid") String versionId, @RequestBody ConfirmationRequest request) {
        contractService.getVersion(contractId, versionId);
        return approvalService.confirm(versionId, request.type(), request.partyName(),
                request.partyRole(), request.partyRoleNote(), request.confirmedBy(), request.note());
    }

    /** 导出版本为 DOCX 并回读校验（严格规范化逐块比对）。 */
    public record ExportRequest(String exportedBy) {}

    @PostMapping("/{id}/versions/{vid}/export")
    public Map<String, Object> export(@PathVariable("id") String contractId,
            @PathVariable("vid") String versionId, @RequestBody ExportRequest request) {
        contractService.getVersion(contractId, versionId);
        return exportService.exportDocx(versionId, request.exportedBy());
    }
}
