package cn.zhishen.contracts;

public interface ReviewProvider {
    ReviewResult review(String normalizedContent);
    String mode();
    String providerName();
    String modelName();
    String promptVersion();
}
