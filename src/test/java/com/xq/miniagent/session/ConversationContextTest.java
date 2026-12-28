package com.xq.miniagent.session;

import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ChatModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 固定对话压缩的顺序、字符边界和记忆恢复契约。 */
class ConversationContextTest {
    private static final SessionMemory EMPTY = new SessionMemory("", "", 0);
    private final ChatModel model = mock(ChatModel.class);

    @ParameterizedTest
    @ValueSource(strings = {"记住：", "记住:"})
    @DisplayName("两种记忆前缀都折叠连续换行，整行去重且恢复时不重复执行指令")
    void remembersWholeNotesOnce(String prefix) {
        ConversationContext initial = new ConversationContext(EMPTY, List.of(), prefix + "甲\r\n\n乙", "", 1024);
        assertEquals("甲 乙", initial.Memory().longMemory());
        ConversationContext repeat = new ConversationContext(initial.Memory(), List.of(), prefix + "甲 乙", "", 1024);
        assertEquals(initial.Memory(), repeat.Memory());
        ConversationContext partial = new ConversationContext(repeat.Memory(), List.of(), prefix + "乙", "", 1024);
        assertEquals("甲 乙\n乙", new ConversationContext(partial.Snapshot()).Memory().longMemory());
        assertThrows(IllegalArgumentException.class,
                () -> new ConversationContext(EMPTY, List.of(), prefix + "  ", "", 1024));
    }

    @Test
    @DisplayName("保留最近六轮并按完整字符截取摘要，不修改之前的快照")
    void compressesWholeTurnsWithoutMutatingExistingSnapshot() {
        List<ConversationTurn> turns = new ArrayList<>();
        turns.add(new ConversationTurn(2, "🌱".repeat(65), "甲\n乙"));
        for (int index = 3; index <= 8; index++) {
            turns.add(new ConversationTurn(index, "问" + index, "答" + index));
        }
        ConversationContext context = new ConversationContext(EMPTY, turns, "继续", "", 2048);
        ContextSnapshot original = context.Snapshot();
        List<ChatMessage> messages = context.Messages(model, List.of());

        assertEquals(7, original.recent().size());
        assertEquals(EMPTY, original.memory());
        assertEquals(turns.subList(1, 7), context.Snapshot().recent());
        assertEquals(2, context.Memory().compressedThrough());
        assertEquals("问 " + "🌱".repeat(64) + "… 答 甲 乙", context.Memory().summary());
        assertEquals("问3", messages.get(2).content());
        assertEquals("答8", messages.get(messages.size() - 2).content());
        assertEquals("继续", messages.getLast().content());
    }

    @Test
    @DisplayName("同样长的工具结果优先缩短最早一条，调用编号和其他结果保持不变")
    void shortensFirstLongestToolResultByCodePoints() {
        ConversationContext context = new ConversationContext(EMPTY, List.of(), "查询", "", 1024);
        context.AddToolResult("first", "🌱".repeat(70));
        context.AddToolResult("second", "字".repeat(70));
        when(model.EstimateInput(anyList(), anyList())).thenReturn(1025L, 1024L);

        List<ChatMessage> messages = context.Messages(model, List.of());

        assertEquals(ChatMessage.ToolOutput("first", "🌱".repeat(35) + "…（工具结果已截短）"), messages.get(2));
        assertEquals(ChatMessage.ToolOutput("second", "字".repeat(70)), messages.get(3));
    }

    @Test
    @DisplayName("小于等于六十四个字符的工具结果不再截断，超预算时拒绝请求")
    void keepsShortToolOutputWhenNothingCanBeCompressed() {
        ConversationContext context = new ConversationContext(EMPTY, List.of(), "继续", "", 1024);
        context.AddToolResult("call", "字".repeat(64));
        when(model.EstimateInput(anyList(), anyList())).thenReturn(1025L);
        assertThrows(IllegalArgumentException.class, () -> context.Messages(model, List.of()));
        assertEquals("字".repeat(64), context.Snapshot().current().getLast().content());
    }
}
