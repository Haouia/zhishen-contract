package com.contractreview.agent;

import com.contractreview.persistence.RunRepository;
import com.contractreview.python.PythonClient;
import com.contractreview.service.ReviewClauseLegalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调度器并发边界测试（B1/B2）。
 *
 * <p>状态迁移乐观锁失败（updated==0）时必须放弃推进并归还槽；线程池已关闭
 * 导致提交被拒时同样必须归还槽，避免槽泄漏。</p>
 */
class RunDispatcherTest {

    private ExecutionSlotManager slots;
    private AgentStateMachine stateMachine;
    private RunRepository runRepository;
    private PythonClient pythonClient;
    private RunDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        slots = mock(ExecutionSlotManager.class);
        stateMachine = mock(AgentStateMachine.class);
        runRepository = mock(RunRepository.class);
        pythonClient = mock(PythonClient.class);
        dispatcher = new RunDispatcher(slots, stateMachine, runRepository, pythonClient,
                mock(ReviewClauseLegalService.class));
    }

    @Test
    void 状态被并发修改时放弃推进并归还槽() {
        when(slots.tryAcquire()).thenReturn(true);
        when(stateMachine.transition(anyString(), any(), any(), anyString())).thenReturn(false);

        assertThat(dispatcher.dispatch("run-1")).isFalse();

        verify(slots).release();
        verify(pythonClient, never()).agentStart(anyString());
        verify(runRepository, never()).updateCheckpointRef(anyString(), anyString());
    }

    @Test
    void 提交线程池被拒时归还执行槽() {
        when(slots.tryAcquire()).thenReturn(true);
        when(stateMachine.transition(anyString(), any(), any(), anyString())).thenReturn(true);
        ReflectionTestUtils.setField(dispatcher, "executor", shutdownExecutor());

        assertThat(dispatcher.dispatch("run-1")).isFalse();

        verify(slots).release();
        verify(pythonClient, never()).agentStart(anyString());
    }

    @Test
    void rerun提交被拒时归还执行槽() {
        when(slots.tryAcquire()).thenReturn(true);
        ReflectionTestUtils.setField(dispatcher, "executor", shutdownExecutor());

        assertThat(dispatcher.rerun("run-1")).isFalse();

        verify(slots).release();
        verify(pythonClient, never()).agentStart(anyString());
    }

    @Test
    void 槽已满时不提交() {
        when(slots.tryAcquire()).thenReturn(false);

        assertThat(dispatcher.dispatch("run-1")).isFalse();

        verify(stateMachine, never()).transition(anyString(), any(), any(), anyString());
        verify(slots, never()).release();
    }

    private ExecutorService shutdownExecutor() {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.shutdown();
        return pool;
    }
}
