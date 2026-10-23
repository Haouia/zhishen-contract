package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayOutputStream;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Chat-completions-compatible adapter. Never logs prompts, credentials or vendor error bodies. */
@Component
@ConditionalOnProperty(name="review.provider", havingValue="http")
public class HttpLlmReviewProvider implements ReviewProvider {
    private final ModelSettings settings;
    private final ReviewPromptFactory prompts;
    private final ObjectMapper mapper;
    private final HttpClient client;

    public HttpLlmReviewProvider(ModelSettings settings, ReviewPromptFactory prompts, ObjectMapper mapper) {
        settings.validate();
        this.settings=settings; this.prompts=prompts;
        this.mapper=mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        client=HttpClient.newBuilder().connectTimeout(settings.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }
    public String mode() { return "http"; }
    public String providerName() { return settings.providerName(); }
    public String modelName() { return settings.model(); }
    public String promptVersion() { return ReviewPromptFactory.VERSION; }
    @PreDestroy public void close() { client.shutdownNow(); }

    public ReviewResult review(String content) {
        return review(content,"REVIEW");
    }
    public ReviewResult review(String content,String kind) {
        String payload;
        try {
            var body=new LinkedHashMap<String,Object>(Map.of("model",settings.model(),"messages",prompts.messages(content,kind),
                    "stream",false,"max_tokens",settings.maxTokens(),"response_format",Map.of("type","json_object")));
            if("AI_ANALYSIS".equals(kind)&&settings.isDeepSeekEndpoint())body.put("thinking",Map.of("type","disabled"));
            payload=mapper.writeValueAsString(body);
        } catch(Exception e) { throw new IllegalStateException("Unable to encode model request"); }
        var request=HttpRequest.newBuilder(settings.endpoint()).timeout(settings.deadline())
                .header("Authorization","Bearer "+settings.apiKey()).header("Content-Type","application/json")
                .header("Accept","application/json").POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        // get(timeout) covers the complete body, including a server that stalls AFTER response headers.
        var future=client.sendAsync(request, info -> new LimitedBody(settings.maxResponseBytes()));
        HttpResponse<byte[]> response;
        try {
            response=future.get(settings.deadline().toMillis(),TimeUnit.MILLISECONDS);
        } catch(TimeoutException e) {
            future.cancel(true);
            throw new ApiException(504,"MODEL_TIMEOUT_UNCERTAIN","模型请求超时，可能已计费；请勿重复提交，请管理员核对请求状态");
        } catch(InterruptedException e) {
            future.cancel(true); Thread.currentThread().interrupt();
            throw new ApiException(503,"MODEL_CALL_UNCERTAIN","模型请求被中断，请管理员核对后再处理");
        } catch(ExecutionException e) {
            Throwable cause=e.getCause();
            while(cause instanceof CompletionException && cause.getCause()!=null) cause=cause.getCause();
            if(cause instanceof ApiException api) throw api;
            if(cause instanceof HttpTimeoutException)
                throw new ApiException(504,"MODEL_TIMEOUT_UNCERTAIN","模型请求超时，可能已计费；请管理员核对请求状态");
            throw new ApiException(502,"MODEL_CALL_UNCERTAIN","模型连接异常，无法确认供应商是否已处理；请管理员核对");
        }
        int status=response.statusCode();
        if(status==401 || status==403) throw new ApiException(502,"MODEL_AUTH_FAILED","模型认证失败，请管理员检查服务端配置");
        if(status==429) throw new ApiException(503,"MODEL_RATE_LIMITED","模型供应商限流；本次没有自动重试");
        if(status>=500) throw new ApiException(502,"MODEL_CALL_UNCERTAIN","模型供应商服务异常，无法确认处理结果；本次没有自动重试");
        if(status!=200) throw new ApiException(502,"MODEL_REQUEST_REJECTED","模型供应商拒绝请求，请管理员检查协议和配置");
        try {
            var envelope=mapper.readTree(response.body());
            var choices=envelope.path("choices");
            if(!choices.isArray() || choices.size()!=1) throw invalid();
            var choice=choices.get(0);
            if(!"stop".equals(choice.path("finish_reason").asText()))
                throw new ApiException(422,"MODEL_RESPONSE_INCOMPLETE","模型响应未正常完成，未保存报告");
            var message=choice.path("message");
            if(!message.path("refusal").isMissingNode() && !message.path("refusal").isNull()) throw invalid();
            var text=message.path("content");
            if(!text.isTextual() || text.asText().isBlank()) throw invalid();
            var output=mapper.readTree(text.asText());
            if(output==null || !output.isObject()) throw invalid();
            String actual=envelope.path("model").asText(settings.model());
            if(actual.isBlank() || actual.length()>100 || actual.chars().anyMatch(c->c<32)) throw invalid();
            var usage=envelope.path("usage");
            return new ReviewResult(output,null,actual,tokens(usage,"prompt_tokens"),
                    tokens(usage,"completion_tokens"),tokens(usage,"total_tokens"));
        } catch(ApiException e) { throw e; }
        catch(Exception e) { throw invalid(); }
    }
    private static ApiException invalid() { return new ApiException(422,"MODEL_OUTPUT_INVALID","模型响应不是有效的结构化结果，未保存报告"); }
    private static Long tokens(JsonNode usage,String name) {
        var v=usage.path(name);
        if(v.isMissingNode() || v.isNull()) return null;
        if(!v.isIntegralNumber() || !v.canConvertToLong() || v.asLong()<0) throw invalid();
        return v.asLong();
    }

    /** Bound bytes BEFORE allocation/parsing; redirects are never followed with the bearer key. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;
        LimitedBody(int limit) { this.limit=limit; }
        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription s) { subscription=s; s.request(1); }
        public void onNext(List<ByteBuffer> buffers) {
            for(var b:buffers) {
                if(b.remaining()>limit-bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new ApiException(502,"MODEL_RESPONSE_TOO_LARGE","模型响应超过安全大小限制"));
                    return;
                }
                byte[] part=new byte[b.remaining()]; b.get(part); bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        public void onError(Throwable t) { result.completeExceptionally(t); }
        public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}
