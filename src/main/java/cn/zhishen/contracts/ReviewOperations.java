package cn.zhishen.contracts;

import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import static cn.zhishen.contracts.Values.num;

/** Read-only admin diagnostics. Worker heartbeat is NOT a request lease renewal. */
@Service
public class ReviewOperations {
    private final Db db;
    private final long staleSeconds, queueWarningSeconds, failureWindowSeconds;
    private final int failureThreshold;
    public ReviewOperations(Db db, ReviewRuntimeSettings runtime,
            @Value("${review.ops.worker-stale-after:30s}") Duration stale,
            @Value("${review.ops.queue-warning-after:60s}") Duration queueWarning,
            @Value("${review.ops.failure-window:15m}") Duration failureWindow,
            @Value("${review.ops.failure-threshold:3}") int failureThreshold) {
        this.db=db;
        if(stale.compareTo(runtime.pollInterval().multipliedBy(3))<0 || stale.toSeconds()<1 || stale.toDays()>1
                || queueWarning.toSeconds()<1 || queueWarning.toDays()>7
                || failureWindow.toSeconds()<1 || failureWindow.toDays()>7 || failureThreshold<1 || failureThreshold>10000)
            throw new IllegalArgumentException("Invalid review operational alert thresholds");
        staleSeconds=stale.toSeconds();queueWarningSeconds=queueWarning.toSeconds();
        failureWindowSeconds=failureWindow.toSeconds();this.failureThreshold=failureThreshold;
    }
    public void heartbeat(String id, int active, int max, boolean successful, int failures,
                          String errorCode, java.sql.Timestamp errorAt) {
        // Error codes are fixed internal categories, never exception messages or model content.
        if(errorCode!=null && !Set.of("WORKER_TICK_FAILED","WORKER_DISPATCH_FAILED").contains(errorCode))
            throw new IllegalArgumentException("Unsupported worker error code");
        db.update("""
            INSERT INTO review_worker_health(worker_id,started_at,last_seen_at,last_success_at,active_count,max_concurrent,
                consecutive_failures,last_error_code,last_error_at)
            VALUES(?,UTC_TIMESTAMP(),UTC_TIMESTAMP(),IF(?,UTC_TIMESTAMP(),NULL),?,?,?,?,?)
            ON DUPLICATE KEY UPDATE last_seen_at=UTC_TIMESTAMP(),
                last_success_at=IF(?,UTC_TIMESTAMP(),last_success_at),active_count=?,max_concurrent=?,
                consecutive_failures=?,last_error_code=?,last_error_at=?
            """,id,successful,active,max,failures,errorCode,errorAt,successful,active,max,failures,errorCode,errorAt);
    }
    public Map<String,Object> snapshot(boolean asynchronous) {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("observed_at",db.one("SELECT UTC_TIMESTAMP() observed_at").get("observed_at"));
        var q=db.one("""
            SELECT COUNT(CASE WHEN status='QUEUED' THEN 1 END) queued,
                COUNT(CASE WHEN status='RUNNING' THEN 1 END) running,
                COUNT(CASE WHEN status='UNCERTAIN' THEN 1 END) uncertain,
                COUNT(CASE WHEN status='RUNNING' AND lease_expires_at<=UTC_TIMESTAMP() THEN 1 END) expired_leases,
                COALESCE(MAX(CASE WHEN status='QUEUED' THEN GREATEST(0,TIMESTAMPDIFF(SECOND,queued_at,UTC_TIMESTAMP())) END),0) oldest_queue_seconds
            FROM review_requests WHERE status IN ('QUEUED','RUNNING','UNCERTAIN')
            """);
        long live=db.count("SELECT COUNT(*) FROM review_worker_health WHERE last_success_at>DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND) AND consecutive_failures=0",staleSeconds);
        long unhealthy=db.count("SELECT COUNT(*) FROM review_worker_health WHERE last_seen_at>DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND) AND consecutive_failures>0",staleSeconds);
        long failures=db.count("SELECT COUNT(*) FROM review_attempts WHERE status IN ('FAILED','UNCERTAIN') AND finished_at>=DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND)",failureWindowSeconds);
        long workerErrors=db.count("SELECT COUNT(*) FROM review_worker_health WHERE last_error_at>=DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND)",failureWindowSeconds);
        q.put("recent_worker_errors",workerErrors);
        q.put("live_workers",live);q.put("unhealthy_workers",unhealthy);q.put("recent_failed_attempts",failures);
        out.put("metrics",q);
        out.put("thresholds",Map.of("worker_stale_seconds",staleSeconds,"queue_warning_seconds",queueWarningSeconds,"failure_window_seconds",failureWindowSeconds,"failure_threshold",failureThreshold));
        // Limit affects display only: fleet counts above query every row.
        out.put("workers",db.all("""
            SELECT worker_id,started_at,last_seen_at,last_success_at,active_count,max_concurrent,consecutive_failures,
                last_error_code,last_error_at,
                CASE WHEN last_seen_at<=DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND) THEN 'STALE'
                     WHEN consecutive_failures>0 OR last_success_at IS NULL OR last_success_at<=DATE_SUB(UTC_TIMESTAMP(),INTERVAL ? SECOND) THEN 'DEGRADED'
                     ELSE 'LIVE' END health
            FROM review_worker_health ORDER BY last_seen_at DESC,worker_id LIMIT 100
            """,staleSeconds,staleSeconds));
        List<Map<String,Object>> alerts=new ArrayList<>();
        if(asynchronous && live==0) alert(alerts,"NO_LIVE_WORKER",num(q.get("queued"))+num(q.get("running"))>0?"critical":"warning",0,"没有健康 Worker 心跳；检查执行进程、数据库连接和 Worker 开关。");
        if(num(q.get("queued"))>0 && num(q.get("oldest_queue_seconds"))>=queueWarningSeconds)
            alert(alerts,"QUEUE_BACKLOG","warning",num(q.get("queued")),"队列等待超过阈值；检查 Worker、并发和额度，不要重复提交。");
        if(num(q.get("expired_leases"))>0) alert(alerts,"LEASE_EXPIRED","critical",num(q.get("expired_leases")),"存在过期运行租约；恢复 Worker 扫描，禁止直接重发。");
        if(num(q.get("uncertain"))>0) alert(alerts,"UNCERTAIN_REQUESTS","warning",num(q.get("uncertain")),"存在结果不确定的请求，请核对调用流水及供应商账单。");
        if(unhealthy>0) alert(alerts,"WORKER_UNHEALTHY","critical",unhealthy,"Worker 最近扫描失败，请检查数据库与进程日志。");
        if(workerErrors>0) alert(alerts,"RECENT_WORKER_ERRORS","warning",workerErrors,"近期 Worker 发生异常；即使扫描已恢复，也应检查固定错误码与运行日志。");
        if(failures>=failureThreshold) alert(alerts,"RECENT_FAILURES","warning",failures,"近期失败或不确定调用达到阈值，请排查接口、超时与输出校验。");
        out.put("alerts",alerts);
        out.put("health",alerts.stream().anyMatch(a->"critical".equals(a.get("severity")))?"critical":alerts.isEmpty()?"healthy":"warning");
        return out;
    }
    private static void alert(List<Map<String,Object>> alerts,String code,String severity,long count,String message) {
        alerts.add(Map.of("code",code,"severity",severity,"count",count,"message",message));
    }
}
