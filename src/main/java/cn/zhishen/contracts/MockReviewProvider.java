package cn.zhishen.contracts;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(name="review.provider", havingValue="mock", matchIfMissing=true)
public class MockReviewProvider implements ReviewProvider {
    private final ReviewService fixtures;
    public MockReviewProvider(ReviewService fixtures) { this.fixtures=fixtures; }
    public ReviewResult review(String content) {
        return new ReviewResult(fixtures.output(content), fixtures.fixture(content).path("sample_id").asText(),
                modelName(), null, null, null);
    }
    public String mode() { return "mock"; }
    public String providerName() { return "mock"; }
    public String modelName() { return "fixture-v1"; }
    public String promptVersion() { return "mock-v1"; }
}
