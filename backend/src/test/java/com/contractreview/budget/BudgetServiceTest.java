package com.contractreview.budget;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.BudgetRepository;
import com.contractreview.persistence.ConfigRepository;
import com.contractreview.persistence.ConfigRepository.BudgetAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 预算服务测试（审计 C4）。
 *
 * <p>覆盖：上限以内/超出、上限未知、释放与结算账实一致、未知费用不写 0。
 * 方法须在调用方事务内执行，故这里只验证账户/流水调用，不启动事务。</p>
 */
class BudgetServiceTest {

    private ConfigRepository configRepository;
    private BudgetRepository budgetRepository;
    private BudgetService service;

    @BeforeEach
    void setUp() {
        configRepository = mock(ConfigRepository.class);
        budgetRepository = mock(BudgetRepository.class);
        service = new BudgetService(configRepository, budgetRepository);
    }

    private void account(long reserved, long spent, Long limit) {
        when(configRepository.findBudgetAccountForUpdate())
                .thenReturn(Optional.of(new BudgetAccount(reserved, spent, limit, 0)));
    }

    @Test
    void 预留未超限时更新账户并记流水() {
        account(10, 20, 100L);

        service.reserve("run-1", 7L, 70L);

        verify(budgetRepository).updateReserved(80);
        verify(budgetRepository).insertLedger("run-1", 7L, "RESERVE", 70, 80, "预算预留");
    }

    @Test
    void 预留超出上限时不发送也不改账户() {
        account(10, 20, 100L);

        assertThatThrownBy(() -> service.reserve("run-1", 7L, 71L))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertCode((ConflictException) e, ErrorCode.BUDGET_EXCEEDED));

        verify(budgetRepository, never()).updateReserved(anyLong());
        verify(budgetRepository, never()).insertLedger(any(), any(), any(), anyLong(), anyLong(), any());
    }

    @Test
    void 上限未知时不设限() {
        account(0, 0, null);

        service.reserve("run-1", 7L, 1_000_000L);

        verify(budgetRepository).updateReserved(1_000_000);
    }

    @Test
    void 零预算允许免费调用但拒绝付费和费用未知的调用() {
        account(0, 0, 0L);
        assertThatThrownBy(() -> service.reserve("run-1", 7L, 1L))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertCode((ConflictException) e, ErrorCode.BUDGET_EXCEEDED));
        assertThatThrownBy(() -> service.reserve("run-1", 8L, null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertCode((ConflictException) e, ErrorCode.BUDGET_EXCEEDED));
        verify(budgetRepository, never()).updateReserved(anyLong());

        service.reserve("run-1", 9L, 0L);
        verify(budgetRepository).insertLedger("run-1", 9L, "RESERVE", 0, 0, "预算预留");
    }

    @Test
    void 释放预留按负数记流水() {
        account(30, 0, 100L);

        service.release("run-1", 7L, 10);

        verify(budgetRepository).updateReserved(20);
        verify(budgetRepository).insertLedger("run-1", 7L, "RELEASE", -10, 20, "释放预留");
    }

    @Test
    void 释放超过预留守恒失败而不钳位() {
        account(5, 0, 100L);

        assertThatThrownBy(() -> service.release("run-1", 7L, 10))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertCode((ConflictException) e, ErrorCode.BUDGET_EXCEEDED));

        verify(budgetRepository, never()).updateReserved(anyLong());
    }

    @Test
    void 结算有实际费用时释放预留并累计花费() {
        account(30, 20, 100L);

        service.settle("run-1", 7L, 10, 6L);

        verify(budgetRepository).updateReserved(20);
        verify(budgetRepository).insertLedger("run-1", 7L, "RELEASE", -10, 20, "结算释放预留");
        verify(budgetRepository).updateSpent(26);
        verify(budgetRepository).insertLedger("run-1", 7L, "SPEND", 6, 26, "实际费用结算");
        verify(budgetRepository, never()).incrementUnknownCostCalls();
    }

    @Test
    void 结算未知费用时只计未知次数不写零() {
        account(30, 20, 100L);

        service.settle("run-1", 7L, 10, null);

        verify(budgetRepository).updateReserved(20);
        verify(budgetRepository).insertLedger("run-1", 7L, "RELEASE", -10, 20, "结算释放预留");
        verify(budgetRepository).incrementUnknownCostCalls();
        verify(budgetRepository, never()).updateSpent(anyLong());
        verify(budgetRepository, never()).insertLedger(any(), any(), eq("SPEND"),
                anyLong(), anyLong(), any());
    }

    @Test
    void 结算预留不足时失败且不落任何账() {
        account(5, 20, 100L);

        assertThatThrownBy(() -> service.settle("run-1", 7L, 10, 6L))
                .isInstanceOf(ConflictException.class);

        verify(budgetRepository, never()).updateReserved(anyLong());
        verify(budgetRepository, never()).updateSpent(anyLong());
        verify(budgetRepository, never()).incrementUnknownCostCalls();
    }

    @Test
    void 预算账户缺失时显式失败() {
        when(configRepository.findBudgetAccountForUpdate()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reserve("run-1", 7L, 1L))
                .isInstanceOf(IllegalStateException.class);
    }

    private static void assertCode(ConflictException e, ErrorCode expected) {
        org.assertj.core.api.Assertions.assertThat(e.errorCode()).isEqualTo(expected);
    }
}
