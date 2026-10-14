package cn.zhishen.contracts;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix="review")
public record ModelSettings(String provider, URI endpoint, String apiKey, String model,
                            boolean externalEnabled, boolean allowLocalHttp,
                            Duration connectTimeout, Duration deadline, int maxTokens, int maxResponseBytes) {
    public void validate() {
        if (!"mock".equals(provider) && !"http".equals(provider))
            throw new IllegalArgumentException("REVIEW_PROVIDER must be mock or http");
        if ("mock".equals(provider)) return;
        if (!externalEnabled) throw new IllegalArgumentException("Explicit REVIEW_EXTERNAL_ENABLED=true is required");
        if (endpoint==null || endpoint.getHost()==null || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null
                || endpoint.getFragment()!=null) throw new IllegalArgumentException("Invalid MODEL_ENDPOINT");
        boolean local=java.util.Set.of("localhost","127.0.0.1","[::1]").contains(endpoint.getHost());
        if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme()) && local && allowLocalHttp))
            throw new IllegalArgumentException("MODEL_ENDPOINT must use HTTPS (explicit local test override only)");
        if (apiKey==null || apiKey.isBlank() || apiKey.chars().anyMatch(c->c<33 || c>126))
            throw new IllegalArgumentException("MODEL_API_KEY is required and must be a printable token");
        if (model==null || model.isBlank() || model.length()>100 || model.chars().anyMatch(c->c<32))
            throw new IllegalArgumentException("MODEL_NAME is required (max 100 characters)");
        if (connectTimeout==null || connectTimeout.isNegative() || connectTimeout.isZero()
                || deadline==null || deadline.isNegative() || deadline.isZero()
                || deadline.compareTo(Duration.ofSeconds(60))>0 || connectTimeout.compareTo(deadline)>0)
            throw new IllegalArgumentException("Timeouts must be positive; connect <= deadline <= 60s");
        if(maxTokens<1 || maxTokens>16384 || maxResponseBytes<1024 || maxResponseBytes>1048576)
            throw new IllegalArgumentException("Invalid model response limits");
        if (isDeepSeekEndpoint()) {
            String path=endpoint.getPath();
            if ((endpoint.getPort()!=-1 && endpoint.getPort()!=443)
                    || !("/chat/completions".equals(path) || "/v1/chat/completions".equals(path)))
                throw new IllegalArgumentException("DeepSeek endpoint must be the official HTTPS chat/completions URL");
            if (!"deepseek-flash".equals(model))
                throw new IllegalArgumentException("DeepSeek V4.1 Flash requires MODEL_NAME=deepseek-flash");
            if (maxTokens<8192)
                throw new IllegalArgumentException("DeepSeek Flash requires MODEL_MAX_TOKENS >= 8192 for the five-rule response");
        }
    }
    public boolean isDeepSeekEndpoint() {
        return "http".equals(provider) && endpoint!=null
                && "api.deepseek.com".equalsIgnoreCase(endpoint.getHost());
    }
    public String providerName() {
        if ("mock".equals(provider)) return "mock";
        return isDeepSeekEndpoint()?"deepseek":"http-compatible";
    }
    @Override public String toString() { return "ModelSettings[provider="+provider+", secrets=REDACTED]"; }
}
