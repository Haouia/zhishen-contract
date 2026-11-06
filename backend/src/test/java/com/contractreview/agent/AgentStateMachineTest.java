package com.contractreview.agent;

import com.contractreview.agent.AgentStateMachine.RunStatus;
import com.contractreview.persistence.RunRepository;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 状态机迁移规则（需求 §5.3）纯逻辑测试。
 */
class AgentStateMachineTest {

    private final AgentStateMachine stateMachine = new AgentStateMachine(null); // canTransition 不触碰 repository

    @Test
    void 合法迁移全部通过() {
        assertThat(stateMachine.canTransition(RunStatus.QUEUED, RunStatus.RUNNING)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.RUNNING, RunStatus.AWAITING_APPROVAL)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.RUNNING, RunStatus.COMPLETED)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.RUNNING, RunStatus.FAILED)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.RUNNING, RunStatus.PENDING)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.AWAITING_APPROVAL, RunStatus.COMPLETED)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.AWAITING_APPROVAL, RunStatus.FAILED)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.PENDING, RunStatus.RUNNING)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.PENDING, RunStatus.COMPLETED)).isTrue();
        assertThat(stateMachine.canTransition(RunStatus.PENDING, RunStatus.FAILED)).isTrue();
    }

    @Test
    void 非法迁移全部拒绝() {
        assertThat(stateMachine.canTransition(RunStatus.QUEUED, RunStatus.QUEUED)).isFalse();
        assertThat(stateMachine.canTransition(RunStatus.QUEUED, RunStatus.COMPLETED)).isFalse();
        assertThat(stateMachine.canTransition(RunStatus.RUNNING, RunStatus.QUEUED)).isFalse();
        assertThat(stateMachine.canTransition(RunStatus.AWAITING_APPROVAL, RunStatus.RUNNING)).isFalse();
        assertThat(stateMachine.canTransition(RunStatus.COMPLETED, RunStatus.FAILED)).isFalse();
        assertThat(stateMachine.canTransition(RunStatus.FAILED, RunStatus.COMPLETED)).isFalse();
        assertThat(stateMachine.canTransition(null, RunStatus.RUNNING)).isFalse();
    }

    @Test
    void transition成功写状态历史() {
        RunRepository repo = mock(RunRepository.class);
        when(repo.updateStatus("r1", "QUEUED", "RUNNING")).thenReturn(1);
        AgentStateMachine sm = new AgentStateMachine(repo);

        assertThat(sm.transition("r1", RunStatus.QUEUED, RunStatus.RUNNING, "开始")).isTrue();
        verify(repo).insertStatusHistory("r1", "QUEUED", "RUNNING", "开始");
    }

    @Test
    void transition非法迁移抛异常() {
        AgentStateMachine sm = new AgentStateMachine(mock(RunRepository.class));
        assertThatThrownBy(() -> sm.transition("r1", RunStatus.QUEUED, RunStatus.COMPLETED, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void transition乐观冲突返回false不写历史() {
        RunRepository repo = mock(RunRepository.class);
        when(repo.updateStatus("r1", "QUEUED", "RUNNING")).thenReturn(0);
        AgentStateMachine sm = new AgentStateMachine(repo);

        assertThat(sm.transition("r1", RunStatus.QUEUED, RunStatus.RUNNING, "开始")).isFalse();
        verify(repo, never()).insertStatusHistory(anyString(), anyString(), anyString(), anyString());
    }
}
