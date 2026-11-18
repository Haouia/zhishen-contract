package com.contractreview.api.rest.runs;

import com.contractreview.agent.RecoveryService;
import com.contractreview.service.ManualReviewService;
import com.contractreview.service.RunQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 运行查询、恢复与人工核对 API（T2.8/T2.7/T5.3）。
 *
 * <p>{@code GET /api/runs/{id}}、{@code /events}、{@code /calls}、{@code POST /api/runs/{id}/recover}、
 * {@code POST /api/runs/{runId}/calls/{callId}/manual-review}。</p>
 */
@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final RunQueryService runQueryService;
    private final RecoveryService recoveryService;
    private final ManualReviewService manualReviewService;

    public RunController(RunQueryService runQueryService, RecoveryService recoveryService,
            ManualReviewService manualReviewService) {
        this.runQueryService = runQueryService;
        this.recoveryService = recoveryService;
        this.manualReviewService = manualReviewService;
    }

    /** 运行完整详情。 */
    @GetMapping("/{id}")
    public Map<String, Object> getRun(@PathVariable("id") String runId) {
        return runQueryService.getRun(runId);
    }

    /** 运行事件流。 */
    @GetMapping("/{id}/events")
    public List<Map<String, Object>> listEvents(@PathVariable("id") String runId) {
        return runQueryService.listEvents(runId);
    }

    /** 运行外部调用（供人工核对）。 */
    @GetMapping("/{id}/calls")
    public List<Map<String, Object>> listCalls(@PathVariable("id") String runId) {
        return runQueryService.listCalls(runId);
    }

    /** 触发单个运行恢复（幂等）：按状态分场景推进（T2.7）。 */
    @PostMapping("/{id}/recover")
    public ResponseEntity<Void> recover(@PathVariable("id") String runId) {
        recoveryService.recover(runId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).build();
    }

    /** 外部调用人工核对请求（T5.3）。 */
    public record ManualReviewRequest(String operator, String vendorBasis,
            String requestSha256, String conclusion, Map<String, Object> modelResponse) {}

    /** 提交发送结果不明调用的手工核对（T5.3）：CONFIRMED_DONE / CONFIRMED_NOT_SENT / INCONCLUSIVE。 */
    @PostMapping("/{runId}/calls/{callId}/manual-review")
    public Map<String, Object> manualReview(@PathVariable("runId") String runId,
            @PathVariable("callId") long callId, @RequestBody ManualReviewRequest request) {
        return manualReviewService.review(runId, callId, request.operator(), request.vendorBasis(),
                request.requestSha256(), request.conclusion(), request.modelResponse());
    }
}
