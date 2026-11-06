package com.contractreview.agent;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 执行槽 Semaphore(2) 纯逻辑测试。
 */
class ExecutionSlotManagerTest {

    @Test
    void 槽容量为2超过即拒绝() {
        ExecutionSlotManager mgr = new ExecutionSlotManager();
        assertThat(mgr.availableSlots()).isEqualTo(ExecutionSlotManager.SLOT_CAPACITY);

        assertThat(mgr.tryAcquire()).isTrue();
        assertThat(mgr.tryAcquire()).isTrue();
        assertThat(mgr.tryAcquire()).isFalse(); // 第三个任务被拒，保持 QUEUED

        mgr.release();
        assertThat(mgr.availableSlots()).isEqualTo(1);
        assertThat(mgr.tryAcquire()).isTrue(); // 归还后可再取
    }
}
