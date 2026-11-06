package com.contractreview.agent;

import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;

/**
 * 执行槽管理器（T2.5）。
 *
 * <p>进程内 {@code Semaphore(2)}：活动任务数最多两个；<strong>槽只绑定 RUNNING</strong>
 * （人工等待态 AWAITING_APPROVAL 不占槽）；空闲时按 queue_position 提升 QUEUED。</p>
 *
 * <p>公平信号量保证 FIFO，与「按 queue_position 提升」一起避免饥饿；容量与
 * Python 端线程池容量（=2）对齐，避免两端调度错配。</p>
 */
@Component
public class ExecutionSlotManager {

    /** 活动执行槽上限（需求 FR-RUN-*：活动任务 ≤2）。 */
    public static final int SLOT_CAPACITY = 2;

    private final Semaphore slots = new Semaphore(SLOT_CAPACITY, true);

    /** 尝试获取一个执行槽（仅绑定 RUNNING；返回 false 表示槽满）。 */
    public boolean tryAcquire() {
        return slots.tryAcquire();
    }

    /** 归还执行槽。 */
    public void release() {
        slots.release();
    }

    /** 当前空闲槽数（诊断/日志用）。 */
    public int availableSlots() {
        return slots.availablePermits();
    }
}
