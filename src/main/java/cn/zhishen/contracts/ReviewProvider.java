package cn.zhishen.contracts;

public interface ReviewProvider {
    ReviewResult review(String normalizedContent);
    default ReviewResult review(String normalizedContent,String kind){
        if(!"REVIEW".equals(kind))throw new ApiException(403,"AI_ANALYSIS_DISABLED","AI 分析需要获批的 HTTP 模型");
        return review(normalizedContent);
    }
    String mode();
    String providerName();
    String modelName();
    String promptVersion();
}
