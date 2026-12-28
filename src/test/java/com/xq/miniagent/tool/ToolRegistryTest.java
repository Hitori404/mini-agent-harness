package com.xq.miniagent.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证登记、检查点恢复和重放校验三条路径遵守同一工具权限边界。 */
class ToolRegistryTest {

    private static final ToolCall CALL = new ToolCall("call-1", "save", "{}");

    @Test
    @DisplayName("原工具消失或定义变化时中止调用，恢复后不能使用原目录以外的新工具")
    void restoresOnlyOriginalTools() {
        Tool original = new TestTool("save", "{}", ToolRetrySafety.READ_ONLY, null);
        Map<String, ToolIdentity> identities = new ToolRegistry(List.of(original)).Identities();
        Tool changed = new TestTool("save", "{\"type\":\"object\"}", ToolRetrySafety.READ_ONLY, null);
        Tool extra = new TestTool("extra", "{}", ToolRetrySafety.READ_ONLY, null);
        ToolRegistry restored = new ToolRegistry(List.of(changed, extra));

        restored.Restore(identities);

        assertThrows(IllegalStateException.class, () -> restored.Execute(CALL));
        assertThrows(UnknownToolOutcome.class, () -> restored.CheckRetry(CALL, identities.get("save")));
        ToolResult unauthorized = restored.Execute(new ToolCall("call-2", "extra", "{}"));
        assertEquals("call-2", unauthorized.callId());
        assertFalse(unauthorized.success());
        assertEquals("未注册工具", restored.DisplayName("extra"));
    }

    @Test
    @DisplayName("只有只读操作或满足原幂等条件的操作能在中断后重放")
    void checksOriginalAndCurrentGuaranteesBeforeRetry() {
        for (ToolRetrySafety safety : ToolRetrySafety.values()) {
            Tool tool = new TestTool("save", "{}", safety, null);
            ToolRegistry registry = new ToolRegistry(List.of(tool));
            if (safety == ToolRetrySafety.READ_ONLY) {
                assertDoesNotThrow(() -> registry.CheckRetry(CALL, tool.Identity()));
            } else {
                assertThrows(UnknownToolOutcome.class, () -> registry.CheckRetry(CALL, tool.Identity()));
            }
        }
        Tool idempotent = new TestTool("save", "{}", ToolRetrySafety.IDEMPOTENT, "v1");
        Tool updated = new TestTool("save", "{}", ToolRetrySafety.IDEMPOTENT, "v2");
        ToolRegistry current = new ToolRegistry(List.of(updated));
        assertDoesNotThrow(() -> current.CheckRetry(CALL, updated.Identity()));
        assertThrows(UnknownToolOutcome.class, () -> current.CheckRetry(CALL, idempotent.Identity()));
    }

    @Test
    @DisplayName("不同远端原名截断后按顺序分配别名，检查点仅保存端点摘要")
    void retainsOriginalNamesForCollidingAliases() {
        String prefix = "a".repeat(64);
        List<ToolDefinition> remote = List.of(new ToolDefinition(prefix + ".read", "读取", "{}"),
                new ToolDefinition(prefix + "_read", "查询", "{}"));
        ExecutorResources provider = new ExecutorResources("", Set.of("current_time"), remote,
                "http://127.0.0.1:1/tools?key=test-credential", new ObjectMapper());
        try (RunResources resources = provider.Open("demo", null)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            String first = "mcp_" + prefix.substring(0, 60);
            String second = "mcp_" + prefix.substring(0, 58) + "_2";
            assertEquals(List.of("current_time", first, second),
                    tools.Definitions().stream().map(ToolDefinition::name).toList());
            Map<String, ToolIdentity> identities = tools.Identities();
            assertEquals(prefix + ".read", identities.get(first).originalName());
            assertEquals(prefix + "_read", identities.get(second).originalName());
            assertTrue(identities.get(first).serviceId().matches("[0-9a-f]{64}"));
            assertFalse(identities.toString().contains("test-credential"));
        }
    }

    /** 工具身份由实例参数决定，不访问真实服务。 */
    private record TestTool(String name, String schema, ToolRetrySafety safety, String condition) implements Tool {

        /** {@inheritDoc} */
        @Override
        public ToolDefinition Definition() {
            return new ToolDefinition(name, "测试", schema);
        }

        /** {@inheritDoc} */
        @Override
        public String Execute(String argumentsJson) {
            throw new AssertionError("不允许执行测试工具");
        }

        /** {@inheritDoc} */
        @Override
        public ToolRetrySafety RetrySafety() {
            return safety;
        }

        /** {@inheritDoc} */
        @Override
        public String IdempotencyCondition() {
            return condition;
        }
    }
}
