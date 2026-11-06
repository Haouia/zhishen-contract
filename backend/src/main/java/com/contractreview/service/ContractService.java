package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.WarningsJson;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ContractRepository.ContractHeader;
import com.contractreview.persistence.ContractRepository.ContractVersionDetail;
import com.contractreview.persistence.ContractRepository.Confirmation;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 合同查询服务（T2.8）。
 *
 * <p>合同主数据、版本、块的只读查询；当前版本指针由本服务维护，正文按「只追加」使用。
 * 响应顶层使用 camelCase（与契约 v1 对齐）。</p>
 */
@Service
public class ContractService {

    private final ContractRepository contractRepository;

    public ContractService(ContractRepository contractRepository) {
        this.contractRepository = contractRepository;
    }

    /** 合同头 + 版本列表。 */
    public Map<String, Object> getContract(String contractId) {
        ContractHeader header = contractRepository.findContractById(contractId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "合同不存在：" + contractId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", header.id());
        result.put("title", header.title());
        result.put("contractType", header.contractType());
        result.put("description", header.description());
        result.put("status", header.status());
        result.put("currentVersionId", header.currentVersionId());
        result.put("createdAt", header.createdAt());
        result.put("versions", contractRepository.findVersionsByContract(contractId).stream()
                .map(this::versionSummary).toList());
        return result;
    }

    /**
     * 版本详情 + 块 + 确认记录。
     *
     * <p>同时校验版本归属：{@code /api/contracts/{A}/versions/{B 的版本}} 必须返回 NOT_FOUND，
     * 否则 URL 里的 contractId 形同虚设（M9）。</p>
     */
    public Map<String, Object> getVersion(String contractId, String versionId) {
        ContractVersionDetail version = contractRepository.findVersionDetailById(versionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "版本不存在：" + versionId));
        if (!version.contractId().equals(contractId)) {
            throw new ConflictException(ErrorCode.NOT_FOUND,
                    "版本不属于该合同：" + versionId);
        }
        Map<String, Object> result = versionSummary(version);
        result.put("blocks", contractRepository.findBlocksByVersion(versionId).stream()
                .map(this::block).toList());
        result.put("confirmations", contractRepository.listConfirmations(versionId).stream()
                .map(this::confirmation).toList());
        return result;
    }

    private Map<String, Object> versionSummary(ContractVersionDetail v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", v.id());
        m.put("contractId", v.contractId());
        m.put("versionNo", v.versionNo());
        m.put("parentVersionId", v.parentVersionId());
        m.put("sourceKind", v.sourceKind());
        m.put("sourceFormat", v.sourceFormat());
        m.put("textSha256", v.textSha256());
        m.put("textCharCount", v.textCharCount());
        m.put("parserName", v.parserName());
        m.put("parserVersion", v.parserVersion());
        m.put("normalizationVersion", v.normalizationVersion());
        m.put("pageCount", v.pageCount());
        m.put("extractionWarnings", WarningsJson.parse(v.extractionWarnings()));
        m.put("createdAt", v.createdAt());
        return m;
    }

    private Map<String, Object> block(ContractBlock b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.blockId());
        m.put("text", b.text());
        m.put("source", b.source());
        m.put("page", b.page());
        return m;
    }

    private Map<String, Object> confirmation(Confirmation c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("contractVersionId", c.contractVersionId());
        m.put("confirmationType", c.confirmationType());
        m.put("partyName", c.partyName());
        m.put("partyRole", c.partyRole());
        m.put("partyRoleNote", c.partyRoleNote());
        m.put("confirmedBy", c.confirmedBy());
        m.put("confirmedAt", c.confirmedAt());
        m.put("note", c.note());
        return m;
    }
}
