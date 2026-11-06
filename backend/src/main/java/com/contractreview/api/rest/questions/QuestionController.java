package com.contractreview.api.rest.questions;

import com.contractreview.service.QuestionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 问答业务 API（T4.4）。
 *
 * <p>创建问答运行（QUEUED，入槽后异步执行）；查询问答结果（业务状态 + 回答 + 引用）。
 * 补充信息按关联原任务的新任务提交（relatedRunId），原任务请求与查询日期不变。</p>
 */
@RestController
@RequestMapping("/api/questions")
public class QuestionController {

    private final QuestionService questionService;

    public QuestionController(QuestionService questionService) {
        this.questionService = questionService;
    }

    /** 创建问答运行（幂等；返回 runId）。 */
    @PostMapping
    public Map<String, Object> createQuestion(@RequestBody QuestionService.CreateQuestionRequest request) {
        String runId = questionService.createQuestionRun(request);
        return Map.of("runId", runId, "status", "QUEUED");
    }

    /** 查询问答结果：业务状态 + 回答/说明 + 实际检索范围 + 引用。 */
    @GetMapping("/{id}/result")
    public Map<String, Object> getResult(@PathVariable String id) {
        return questionService.getQuestionResult(id);
    }
}
