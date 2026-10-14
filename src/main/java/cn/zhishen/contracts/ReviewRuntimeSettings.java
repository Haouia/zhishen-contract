package cn.zhishen.contracts;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Non-secret operational controls for the durable model worker. */
@Component
public class ReviewRuntimeSettings {
    private final boolean asynchronous;
    private final boolean workerEnabled;
    private final Duration pollInterval;
    private final Duration leaseDuration;
    private final int maxConcurrent;
    private final int dailyAttemptLimit;
    private final long dailyTokenLimit;

    public ReviewRuntimeSettings(
            @Value("${review.async-enabled:true}") boolean asynchronous,
            @Value("${review.worker-enabled:true}") boolean workerEnabled,
            @Value("${review.worker-poll-interval:1s}") Duration pollInterval,
            @Value("${review.worker-lease-duration:90s}") Duration leaseDuration,
            @Value("${review.max-concurrent:2}") int maxConcurrent,
            @Value("${review.daily-attempt-limit:20}") int dailyAttemptLimit,
            @Value("${review.daily-token-limit:200000}") long dailyTokenLimit) {
        this.asynchronous=asynchronous; this.workerEnabled=workerEnabled; this.pollInterval=pollInterval;
        this.leaseDuration=leaseDuration; this.maxConcurrent=maxConcurrent;
        this.dailyAttemptLimit=dailyAttemptLimit; this.dailyTokenLimit=dailyTokenLimit;
        if(pollInterval.isNegative()||pollInterval.isZero()||leaseDuration.compareTo(Duration.ofSeconds(10))<0
                || maxConcurrent<1||maxConcurrent>32||dailyAttemptLimit<1||dailyAttemptLimit>1000
                || dailyTokenLimit<1||dailyTokenLimit>1_000_000_000L)
            throw new IllegalArgumentException("Invalid review worker or budget settings");
    }
    public boolean asynchronousFor(ReviewProvider provider) { return asynchronous && "http".equals(provider.mode()); }
    public boolean workerEnabled() { return workerEnabled; }
    public Duration pollInterval() { return pollInterval; }
    public Duration leaseDuration() { return leaseDuration; }
    public int maxConcurrent() { return maxConcurrent; }
    public int dailyAttemptLimit() { return dailyAttemptLimit; }
    public long dailyTokenLimit() { return dailyTokenLimit; }
}
