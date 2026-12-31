package com.xq.miniagent.task;

import com.xq.miniagent.agent.MessageOptions.Budget;
import com.xq.miniagent.task.mapper.TaskStepMapper.Consumption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 覆盖 R06 三档派发边界。 */
class ExecutionBudgetTest {
    @ParameterizedTest
    @EnumSource(Budget.class)
    @DisplayName("从累计用量恢复后，耗时、工具尝试及输入 Token 上限分别生效")
    void enforces(Budget level) {
        ExecutionBudget budget = ExecutionBudget.forLevel(level);
        Consumption near = new Consumption(budget.seconds() - 1, budget.calls(), budget.tokens() - 1);
        assertDoesNotThrow(() -> budget.require(near, false, 1));
        assertThrows(ExecutionBudget.Exhausted.class, () -> budget.require(near, true, 0));
        assertThrows(ExecutionBudget.Exhausted.class, () -> budget.require(near, false, 2));
        assertThrows(ExecutionBudget.Exhausted.class,
                () -> budget.require(new Consumption(budget.seconds(), 0, 0), false, 1));
    }
}
