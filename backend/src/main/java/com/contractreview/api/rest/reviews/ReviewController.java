package com.contractreview.api.rest.reviews;

import com.contractreview.service.ApprovalService;
import com.contractreview.service.ReviewService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 审查业务 API（T2.5/T2.8/T4.3）。
 *
 * <p>创建审查运行（QUEUED，入槽后异步执行）；查询审查结果（报告 + 修改候选 + 决定）；
 * 提交修改决定（幂等，逐条接受/拒绝，冲突组合整体拒绝）。</p>
 */
@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    private final ReviewService reviewService;
    private final ApprovalService approvalService;

    public ReviewController(ReviewService reviewService, ApprovalService approvalService) {
        this.reviewService = reviewService;
        this.approvalService = approvalService;
    }

    /** 创建审查运行（幂等；返回 runId）。 */
    @PostMapping
    public Map<String, Object> createReview(@RequestBody ReviewService.CreateReviewRequest request) {
        String runId = reviewService.createReviewRun(request);
        return Map.of("runId", runId, "status", "QUEUED");
    }

    /** 查询审查结果：报告 + 修改候选 + 决定（若有）。 */
    @GetMapping("/{id}/result")
    public Map<String, Object> getResult(@PathVariable String id) {
        return reviewService.getResult(id);
    }

    /** 提交修改决定（幂等；acceptedIds 为接受的候选 candidateId 集合，其余拒绝）。 */
    public record DecisionRequest(List<String> acceptedIds, String operator) {}

    @PostMapping("/{id}/decision")
    public Map<String, Object> submitDecision(@PathVariable String id,
            @RequestBody DecisionRequest request) {
        ApprovalService.DecisionResult result = approvalService.applyDecision(
                id, request.acceptedIds(), request.operator());
        return Map.of(
                "decisionId", result.decisionId(),
                "resultVersionId", result.resultVersionId() == null ? "" : result.resultVersionId(),
                "noContentChange", result.noContentChange(),
                "reused", result.reused(),
                "acceptedCount", result.acceptedCount(),
                "rejectedCount", result.rejectedCount());
    }
}
