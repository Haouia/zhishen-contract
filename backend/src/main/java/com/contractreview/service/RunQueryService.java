package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ExternalCallRepository.ExternalCall;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunDetail;
import com.contractreview.persistence.RunRepository.RunEvent;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行查询服务（T2.8）。
 *
 * <p>查询运行详情、事件流与外部调用（供前端与人工核对）。</p>
 */
@Service
public class RunQueryService {

    private final RunRepository runRepository;
    private final ExternalCallRepository externalCallRepository;

    public RunQueryService(RunRepository runRepository, ExternalCallRepository externalCallRepository) {
        this.runRepository = runRepository;
        this.externalCallRepository = externalCallRepository;
    }

    /** 运行完整详情。 */
    public Map<String, Object> getRun(String runId) {
        RunDetail run = runRepository.findRunById(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.id());
        m.put("runType", run.runType());
        m.put("status", run.status());
        m.put("mode", run.mode());
        m.put("contractVersionId", run.contractVersionId());
        m.put("knowledgeBaseVersionId", run.knowledgeBaseVersionId());
        m.put("reviewRuleVersionId", run.reviewRuleVersionId());
        m.put("modelProfileId", run.modelProfileId());
        m.put("modelIdentifier", run.modelIdentifier());
        m.put("queryDate", run.queryDate());
        m.put("requestSha256", run.requestSha256());
        m.put("checkpointRef", run.checkpointRef());
        m.put("queuePosition", run.queuePosition());
        m.put("modelRounds", run.modelRounds());
        m.put("toolCalls", run.toolCalls());
        m.put("structureRetries", run.structureRetries());
        m.put("mcpSearchCount", run.mcpSearchCount());
        m.put("webSearchCount", run.webSearchCount());
        m.put("mcpFetchCount", run.mcpFetchCount());
        m.put("webFetchCount", run.webFetchCount());
        m.put("inputTokens", run.inputTokens());
        m.put("outputTokens", run.outputTokens());
        m.put("totalTokens", run.totalTokens());
        m.put("elapsedMs", run.elapsedMs());
        m.put("costEstimateMicro", run.costEstimateMicro());
        m.put("costCurrency", run.costCurrency());
        m.put("costKnown", run.costKnown());
        m.put("errorCode", run.errorCode());
        m.put("errorMessage", run.errorMessage());
        m.put("createdAt", run.createdAt());
        m.put("startedAt", run.startedAt());
        m.put("finishedAt", run.finishedAt());
        return m;
    }

    /** 运行时间线（状态迁移和事件按发生时间排序）。 */
    public List<Map<String, Object>> listEvents(String runId) {
        requireRun(runId);
        return runRepository.findEventsByRunId(runId).stream().map(this::event).toList();
    }

    /** 运行外部调用（按 step_no 升序）。 */
    public List<Map<String, Object>> listCalls(String runId) {
        requireRun(runId);
        return externalCallRepository.findCallsByRunId(runId).stream().map(this::call).toList();
    }

    private void requireRun(String runId) {
        runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
    }

    private Map<String, Object> event(RunEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id());
        m.put("seqNo", e.seqNo());
        m.put("eventType", e.eventType());
        m.put("toolName", e.toolName());
        m.put("status", e.status());
        m.put("message", e.message());
        m.put("detailsJson", e.detailsJson());
        m.put("elapsedMs", e.elapsedMs());
        m.put("createdAt", e.createdAt());
        return m;
    }

    private Map<String, Object> call(ExternalCall c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("stepNo", c.stepNo());
        m.put("callKind", c.callKind());
        m.put("provider", c.provider());
        m.put("toolName", c.toolName());
        m.put("requestSha256", c.requestSha256());
        m.put("sendState", c.sendState());
        m.put("responsePayload", c.responsePayload());
        m.put("responseSha256", c.responseSha256());
        m.put("reusedFromCallId", c.reusedFromCallId());
        m.put("usageJson", c.usageJson());
        m.put("latencyMs", c.latencyMs());
        m.put("costEstimateMicro", c.costMicro());
        m.put("costCurrency", c.costCurrency());
        m.put("costKnown", c.costKnown());
        m.put("errorCode", c.errorCode());
        m.put("errorMessage", c.errorMessage());
        return m;
    }
}
