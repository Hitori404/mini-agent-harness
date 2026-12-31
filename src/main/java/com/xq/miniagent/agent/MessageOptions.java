package com.xq.miniagent.agent;

import java.util.HashSet;
import java.util.List;

/**
 * 当前消息的显式选择。services 为服务编号与版本，files 为文件版本编号，均不含凭据和原件。
 * budget 指定轮次档位，python、memory 分别同意离线分析与召回个人记忆。
 */
public record MessageOptions(Budget budget, List<String> services, List<String> files,
                             Boolean python, Boolean memory, Long modelRevision) {
    /** 缺省标准档，拒绝重复或畸形标识，避免重复绑定同一原件。 */
    public MessageOptions {
        budget = budget == null ? Budget.STANDARD : budget;
        python = Boolean.TRUE.equals(python);
        memory = Boolean.TRUE.equals(memory);
        services = check(services, 16);
        files = check(files, 5);
    }

    private static List<String> check(List<String> ids, int max) {
        if (ids == null) {
            return List.of();
        }
        if (ids.size() > max || ids.stream().anyMatch(id -> id == null || !id.matches("[a-zA-Z0-9_-]{1,100}"))
                || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("选择的文件或服务编号无效。");
        }
        return List.copyOf(ids);
    }

    /** 每档预算的最大模型轮数。 */
    public enum Budget {
        /** 快速任务。 */
        QUICK(8),
        /** 新工作台默认。 */
        STANDARD(16),
        /** 复杂任务。 */
        COMPLEX(32);

        private final int rounds;

        Budget(int rounds) {
            this.rounds = rounds;
        }

        /** 最后一轮只允许生成答复。 */
        public int rounds() {
            return rounds;
        }
    }
}
