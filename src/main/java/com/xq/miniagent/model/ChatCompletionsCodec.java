package com.xq.miniagent.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 在核心消息与 Chat Completions 报文间转换，不持有连接配置或访问凭据。 */
@RequiredArgsConstructor
final class ChatCompletionsCodec {

    private static final String FUNCTION = "function";
    private final ObjectMapper mapper;

    /** 仅在模型允许选择工具时写入 tools，最后一轮必须省略该字段。 */
    String encode(String modelName, List<ChatMessage> messages, List<ToolDefinition> tools) {
        return mapper.writeValueAsString(new Request(modelName, encodeMessages(messages), encodeTools(tools)));
    }

    /** 预算沿用两个数组分别取整的算法，不计模型名和外层字段，即使工具列表为空也估算空数组。 */
    long estimateInput(List<ChatMessage> messages, List<ToolDefinition> tools) {
        return TokenCounter.Estimate(mapper.valueToTree(encodeMessages(messages)).toString())
                + TokenCounter.Estimate(mapper.valueToTree(encodeTools(tools)).toString());
    }

    /** 先读原始用量，再验证第一条候选。拒收回复时只携带已知用量，不估算无效正文。 */
    ModelReply decode(String requestJson, String responseJson) {
        JsonNode response;
        try {
            response = mapper.readTree(responseJson);
        } catch (JacksonException exception) {
            // 解析异常可能引用原始响应，不能让异常链把正文带出协议边界。
            throw new RejectedModelReply("模型服务返回的内容无法解析为 JSON。", null, null);
        }

        JsonNode choice = response.path("choices").path(0);
        JsonNode usage = response.path("usage");
        Long input = readTokenCount(usage.path("prompt_tokens"));
        Long output = readTokenCount(usage.path("completion_tokens"));
        ChatMessage message;
        try {
            message = readMessage(choice);
        } catch (IllegalStateException exception) {
            throw new RejectedModelReply(exception.getMessage(), input, output);
        }
        long inputTokens = input == null ? TokenCounter.Estimate(requestJson) : input;
        long outputTokens = output == null ? TokenCounter.Estimate(choice.path("message").toString()) : output;
        return new ModelReply(message, inputTokens, outputTokens, input == null || output == null);
    }

    private List<Message> encodeMessages(List<ChatMessage> messages) {
        List<Message> encoded = new ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            List<Invocation> calls = new ArrayList<>(message.toolCalls().size());
            for (ToolCall call : message.toolCalls()) {
                calls.add(new Invocation(call.id(), FUNCTION, new Arguments(call.name(), call.argumentsJson())));
            }
            encoded.add(new Message(message.role(), message.content(), message.toolCallId(), calls));
        }
        return encoded;
    }

    private List<ToolDeclaration> encodeTools(List<ToolDefinition> tools) {
        List<ToolDeclaration> encoded = new ArrayList<>(tools.size());
        for (ToolDefinition tool : tools) {
            JsonNode parameters = mapper.readTree(tool.parametersJson());
            encoded.add(new ToolDeclaration(FUNCTION, new Definition(tool.name(), tool.description(), parameters)));
        }
        return encoded;
    }

    /** 必须区分消息字段缺失、显式空值和错误类型，避免自动类型转换把无效指令交给工具。 */
    private ChatMessage readMessage(JsonNode choice) {
        String finishReason = choice.path("finish_reason").stringValue("");
        if ("length".equals(finishReason) || "content_filter".equals(finishReason)) {
            throw new IllegalStateException("模型回复被截断或过滤。");
        }
        if (!(choice.path("message") instanceof ObjectNode message)
                || !"assistant".equals(message.path("role").stringValue(""))) {
            throw new IllegalStateException("模型响应缺少助手消息。");
        }

        JsonNode content = message.path("content");
        if (!content.isMissingNode() && !content.isNull() && !content.isString()) {
            throw new IllegalStateException("模型回复的正文格式错误。");
        }
        JsonNode toolCalls = message.path("tool_calls");
        if (!toolCalls.isMissingNode() && !toolCalls.isNull() && !toolCalls.isArray()) {
            throw new IllegalStateException("模型返回的工具调用列表格式错误。");
        }
        if (toolCalls.isEmpty()) {
            if ("tool_calls".equals(finishReason) || content.stringValue("").isBlank()) {
                throw new IllegalStateException("模型回复缺少正文或工具调用。");
            }
            return ChatMessage.Text("assistant", content.stringValue());
        }
        return new ChatMessage("assistant", content.stringValue(null), readCalls(toolCalls), null);
    }

    /** 校验完同一轮的所有调用才返回，防止执行到一半才发现后续编号重复。 */
    private List<ToolCall> readCalls(JsonNode toolCalls) {
        Set<String> callIds = new HashSet<>();
        List<ToolCall> calls = new ArrayList<>(toolCalls.size());
        for (JsonNode item : toolCalls) {
            String callId = item.path("id").stringValue("");
            JsonNode function = item.path(FUNCTION);
            String name = function.path("name").stringValue("");
            JsonNode arguments = function.path("arguments");
            if (callId.isBlank() || !FUNCTION.equals(item.path("type").stringValue(""))
                    || name.isBlank() || !arguments.isString()) {
                throw new IllegalStateException("模型返回的工具调用格式错误。");
            }
            if (!callIds.add(callId)) {
                throw new IllegalStateException("模型返回了重复的工具调用编号。");
            }
            calls.add(new ToolCall(callId, name, arguments.stringValue()));
        }
        return calls;
    }

    /** 负数、溢出值和非整数都按缺失处理，合法的零用量必须保留。 */
    private Long readTokenCount(JsonNode count) {
        if (!count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() < 0) {
            return null;
        }
        return count.longValue();
    }

    /** 模型名、顺序消息和本轮可用工具。保留原请求的字段顺序。 */
    @JsonPropertyOrder({"model", "messages", "tools"})
    private record Request(String model, List<Message> messages,
                           @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ToolDeclaration> tools) {
    }

    /** 助手调用工具时正文可以为空，工具结果必须携带原调用编号。 */
    @JsonPropertyOrder({"role", "content", "tool_call_id", "tool_calls"})
    private record Message(String role, @JsonInclude(JsonInclude.Include.ALWAYS) String content,
                           @JsonProperty("tool_call_id") @JsonInclude(JsonInclude.Include.NON_NULL) String toolCallId,
                           @JsonProperty("tool_calls") @JsonInclude(JsonInclude.Include.NON_EMPTY)
                           List<Invocation> toolCalls) {
    }

    /** 助手发起的函数调用，编号仅在本轮内要求唯一。 */
    @JsonPropertyOrder({"id", "type", "function"})
    private record Invocation(String id, String type, Arguments function) {
    }

    /** 已发出的参数保留原始 JSON 字符串，不在对话历史中二次解析。 */
    @JsonPropertyOrder({"name", "arguments"})
    private record Arguments(String name, String arguments) {
    }

    /** 本轮向模型声明的函数类型与定义。 */
    @JsonPropertyOrder({"type", "function"})
    private record ToolDeclaration(String type, Definition function) {
    }

    /** 向模型提供的函数名、可空说明与动态参数结构。 */
    @JsonPropertyOrder({"name", "description", "parameters"})
    private record Definition(String name, @JsonInclude(JsonInclude.Include.ALWAYS) String description,
                              JsonNode parameters) {
    }
}
