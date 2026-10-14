package cn.zhishen.contracts;

import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** A bounded local pool; MySQL leases and the runtime lock also fence other JVMs. */
@Component
public class ReviewWorker {
    private static final Logger LOG=LoggerFactory.getLogger(ReviewWorker.class);
    private final ReviewApplicationService reviews;
    private final ReviewRuntimeSettings settings;
    private final ReviewOperations operations;
    private int consecutiveFailures;
    private volatile Failure lastFailure;
    private record Failure(String code, java.sql.Timestamp at) {}
    private final String workerId="worker-"+UUID.randomUUID();
    private final ExecutorService executor;
    private final AtomicInteger active=new AtomicInteger();
    public ReviewWorker(ReviewApplicationService reviews,ReviewRuntimeSettings settings,ReviewOperations operations) {
        this.reviews=reviews;this.settings=settings;this.operations=operations;
        this.executor=Executors.newFixedThreadPool(settings.maxConcurrent(),r->{
            var thread=new Thread(r,"model-review-worker");thread.setDaemon(true);return thread;
        });
    }
    @Scheduled(fixedDelayString="${review.worker-poll-interval:1s}")
    public void tick() {
        if(!settings.workerEnabled() || executor.isShutdown() || !"async".equals(reviews.publicConfiguration().get("processing"))) return;
        try {
            reviews.recoverExpiredLeases();
            publishHeartbeat(true,0);
            if(consecutiveFailures>0) LOG.info("Review worker recovered after {} failed scans",consecutiveFailures);
            consecutiveFailures=0;
            int available=settings.maxConcurrent()-active.get();
            for(int i=0;i<available;i++) {
                active.incrementAndGet();
                try { executor.submit(()->{
                    try { reviews.processNext(workerId); }
                    catch(Exception e) { lastFailure=new Failure("WORKER_DISPATCH_FAILED",Db.now()); LOG.error("Review dispatch failed: {}",e.getClass().getSimpleName()); }
                    finally { active.decrementAndGet(); }
                }); } catch(RejectedExecutionException e) { active.decrementAndGet(); }
            }
        } catch(Exception e) {
            consecutiveFailures=Math.min(Integer.MAX_VALUE-1,consecutiveFailures)+1;
            lastFailure=new Failure("WORKER_TICK_FAILED",Db.now());
            // Log state transitions, not every failed one-second scan; never log exception contents.
            if(consecutiveFailures==1) LOG.error("Review worker unavailable: {}",e.getClass().getSimpleName());
            try { publishHeartbeat(false,consecutiveFailures); } catch(Exception ignored) { /* DB may be unavailable. */ }
        }
    }
    private void publishHeartbeat(boolean success,int failures) {
        Failure error=lastFailure;
        operations.heartbeat(workerId,active.get(),settings.maxConcurrent(),success,failures,
                error==null?null:error.code(),error==null?null:error.at());
    }
    @PreDestroy public void close() { executor.shutdownNow(); }
}
