package com.contractreview.agent;

import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.DecisionRepository;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import com.contractreview.python.PythonClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 重启恢复四场景测试（B1：无检查点时只在迁移成功后才写 error）。
 */
class RecoveryServiceTest {

    private RunRepository runRepository;
    private ExternalCallRepository externalCallRepository;
    private RunDispatcher runDispatcher;
    private AgentStateMachine stateMachine;
    private PythonClient pythonClient;
    private RecoveryService recoveryService;

    @BeforeEach
    void setUp() {
        runRepository = mock(RunRepository.class);
        externalCallRepository = mock(ExternalCallRepository.class);
        runDispatcher = mock(RunDispatcher.class);
        stateMachine = mock(AgentStateMachine.class);
        pythonClient = mock(PythonClient.class);
        recoveryService = new RecoveryService(runRepository, externalCallRepository, runDispatcher,
                stateMachine, pythonClient, mock(DecisionRepository.class), mock(ResultRepository.class));
    }

    @Test
    void 启动恢复不重复调度本次刚启动的排队任务() {
        givenRun("RUNNING");
        when(runRepository.findCheckpointRef("run-1")).thenReturn(Optional.of("run-1"));
        when(runDispatcher.rerun("run-1")).thenReturn(true);
        AtomicBoolean promoted = new AtomicBoolean();
        doAnswer(invocation -> { promoted.set(true); return null; }).when(runDispatcher).promoteQueued();
        when(runRepository.findRunIdsByStatus("RUNNING"))
                .thenAnswer(invocation -> promoted.get() ? List.of("run-1", "new-run") : List.of("run-1"));
        when(runRepository.findRunHeader("new-run")).thenReturn(Optional.of(new RunHeader(
                "new-run", "QUESTION", "RUNNING", "LIVE", null, "kb-1", null,
                "model-1", "deepseek-chat", LocalDate.now())));
        when(runRepository.findCheckpointRef("new-run")).thenReturn(Optional.of("new-run"));

        recoveryService.recoverAllOnStartup();

        verify(runDispatcher).promoteQueued();
        verify(runDispatcher).rerun("run-1");
        verify(runDispatcher, never()).rerun("new-run");
        verify(externalCallRepository, never()).markSendingAsUncertainByRun(eq("new-run"), anyString(), anyString());
    }

    @Test
    void QUEUED重回队列() {
        givenRun("QUEUED");

        recoveryService.recover("run-1");

        verify(runDispatcher).promoteQueued();
        verifyNoInteractions(stateMachine, pythonClient);
    }

    @Test
    void AWAITING_APPROVAL不动() {
        givenRun("AWAITING_APPROVAL");

        recoveryService.recover("run-1");

        verifyNoInteractions(stateMachine, pythonClient, runDispatcher);
    }

    @Test
    void RESERVED外部调用保守转PENDING() {
        givenRun("RUNNING");
        when(externalCallRepository.hasPendingCalls("run-1")).thenReturn(true);
        when(stateMachine.transition("run-1", AgentStateMachine.RunStatus.RUNNING,
                AgentStateMachine.RunStatus.PENDING, "存在发送结果不明调用，保守转待人工核对"))
                .thenReturn(true);

        recoveryService.recover("run-1");

        verify(stateMachine).transition("run-1", AgentStateMachine.RunStatus.RUNNING,
                AgentStateMachine.RunStatus.PENDING, "存在发送结果不明调用，保守转待人工核对");
        verify(runDispatcher, never()).rerun(anyString());
    }

    @Test
    void 有检查点时重新入槽() {
        givenRun("RUNNING");
        when(externalCallRepository.hasPendingCalls("run-1")).thenReturn(false);
        when(runRepository.findCheckpointRef("run-1")).thenReturn(Optional.of("run-1"));
        when(runDispatcher.rerun("run-1")).thenReturn(true);

        recoveryService.recover("run-1");

        verify(runDispatcher).rerun("run-1");
        verify(stateMachine, never()).transition(anyString(), any(), any(), anyString());
    }

    @Test
    void 无检查点且迁移成功时写错误并转FAILED() {
        givenRun("RUNNING");
        when(externalCallRepository.hasPendingCalls("run-1")).thenReturn(false);
        when(runRepository.findCheckpointRef("run-1")).thenReturn(Optional.empty());
        when(stateMachine.transition("run-1", AgentStateMachine.RunStatus.RUNNING,
                AgentStateMachine.RunStatus.FAILED, "无检查点，禁止盲重放")).thenReturn(true);

        recoveryService.recover("run-1");

        verify(runRepository).updateError("run-1", ErrorCode.RECOVERY_NO_CHECKPOINT.code(),
                ErrorCode.RECOVERY_NO_CHECKPOINT.defaultMessage());
    }

    @Test
    void 无检查点但状态已被并发修改时不写错误() {
        givenRun("RUNNING");
        when(externalCallRepository.hasPendingCalls("run-1")).thenReturn(false);
        when(runRepository.findCheckpointRef("run-1")).thenReturn(Optional.empty());
        when(stateMachine.transition(eq("run-1"), eq(AgentStateMachine.RunStatus.RUNNING),
                eq(AgentStateMachine.RunStatus.FAILED), anyString())).thenReturn(false);

        recoveryService.recover("run-1");

        verify(runRepository, never()).updateError(anyString(), anyString(), anyString());
    }

    private void givenRun(String status) {
        when(runRepository.findRunHeader("run-1")).thenReturn(Optional.of(new RunHeader(
                "run-1", "REVIEW", status, "OFFLINE", "ver-1", "kb-1", "rule-1",
                "model-1", "offline-dummy", LocalDate.now())));
    }
}
