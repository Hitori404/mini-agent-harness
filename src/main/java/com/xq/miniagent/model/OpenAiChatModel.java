package com.xq.miniagent.model;

import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 通过兼容 OpenAI Chat Completions 的 HTTP 接口调用模型，读取回复和用量。
 */
@Component
public class OpenAiChatModel implements ChatModel {

    private final ObjectMapper objectMapper;
    private final String modelUrl;
    private final String modelName;
    private final String apiKey;
    private final HttpClient httpClient;

    /** 用 mapper 编解码测试服务或代理请求，地址 modelUrl 和模型 modelName 均不取自任务正文。 */
    public static OpenAiChatModel ForExecutor(ObjectMapper mapper, String modelUrl, String modelName) {
        return new OpenAiChatModel(mapper, modelUrl, modelName, null);
    }

    /**
     * 保存模型配置并创建可复用的 HTTP 客户端。
     *
     * @param objectMapper 用于读写 JSON 的转换器
     * @param modelUrl 模型接口的完整地址
     * @param modelName 模型服务识别的模型名称
     * @param apiKey 模型服务的访问密钥
     */
    public OpenAiChatModel(ObjectMapper objectMapper,
                           @Value("${agent.model.url}") String modelUrl,
                           @Value("${agent.model.name}") String modelName,
                           @Value("${agent.model.api-key}") String apiKey) {
        this.objectMapper = objectMapper;
        this.modelUrl = modelUrl;
        this.modelName = modelName;
        this.apiKey = apiKey;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 将当前对话和可用工具发给模型，读取第一条助手消息。
     *
     * @param messages 本轮对话消息
     * @param tools 可用工具定义，空列表表示本轮不提供工具
     * @return 助手消息和本轮 Token 用量
     */
    @Override
    public ModelReply Chat(List<ChatMessage> messages, List<ToolDefinition> tools) {
        if (modelUrl.isBlank() || modelName.isBlank() || (apiKey != null && apiKey.isBlank())) {
            throw new IllegalStateException("请配置 AGENT_MODEL_URL、AGENT_MODEL_NAME 和 AGENT_MODEL_API_KEY。");
        }

        ObjectNode requestBody = objectMapper.createObjectNode();
        requestBody.put("model", modelName);
        requestBody.set("messages", Messages(messages));
        if (!tools.isEmpty()) {
            requestBody.set("tools", Definitions(tools));
        }

        String requestJson = objectMapper.writeValueAsString(requestBody);
        String responseJson = Send(requestJson);
        try {
            JsonNode response = objectMapper.readTree(responseJson);
            JsonNode choice = response.path("choices").path(0);
            JsonNode usage = response.path("usage");
            JsonNode promptTokens = usage.path("prompt_tokens");
            JsonNode completionTokens = usage.path("completion_tokens");
            boolean hasInput = HasTokenCount(promptTokens);
            boolean hasOutput = HasTokenCount(completionTokens);
            ChatMessage message;
            try {
                message = ReadMessage(choice);
            } catch (IllegalStateException exception) {
                throw new RejectedModelReply(exception.getMessage(), hasInput ? promptTokens.longValue() : null,
                        hasOutput ? completionTokens.longValue() : null);
            }
            long inputTokens = hasInput ? promptTokens.longValue() : TokenCounter.Estimate(requestJson);
            long outputTokens = hasOutput ? completionTokens.longValue() : TokenCounter.Estimate(choice.path("message").toString());
            return new ModelReply(message, inputTokens, outputTokens, !hasInput || !hasOutput);
        } catch (JacksonException exception) {
            throw new RejectedModelReply("模型服务返回的内容无法解析为 JSON。", null, null);
        }
    }

    /** 根据编码后的消息 messages 和工具 definitions 估算输入，不调用模型。 */
    @Override
    public long EstimateInput(List<ChatMessage> messages, List<ToolDefinition> definitions) {
        return TokenCounter.Estimate(Messages(messages).toString())
                + TokenCounter.Estimate(Definitions(definitions).toString());
    }

    /** 将 messages 转成协议消息，保留助手提出的调用及对应结果的编号。 */
    private ArrayNode Messages(List<ChatMessage> messages) {
        ArrayNode encoded = objectMapper.createArrayNode();
        // 按原始对话顺序写入角色、正文和对应的调用信息。
        for (ChatMessage message : messages) {
            ObjectNode node = encoded.addObject().put("role", message.role()).put("content", message.content());
            if (message.toolCallId() != null) {
                node.put("tool_call_id", message.toolCallId());
            }
            if (!message.toolCalls().isEmpty()) {
                ArrayNode calls = node.putArray("tool_calls");
                // 一条助手消息中可能同时提出多个函数调用。
                for (ToolCall call : message.toolCalls()) {
                    ObjectNode item = calls.addObject().put("id", call.id()).put("type", "function");
                    item.putObject("function").put("name", call.name()).put("arguments", call.argumentsJson());
                }
            }
        }
        return encoded;
    }

    /** 将 definitions 中的参数结构转换为 Chat Completions 的 JSON 对象。 */
    private ArrayNode Definitions(List<ToolDefinition> definitions) {
        ArrayNode tools = objectMapper.createArrayNode();
        // 只声明本轮允许调用的工具。
        for (ToolDefinition definition : definitions) {
            ObjectNode function = tools.addObject().put("type", "function").putObject("function");
            function.put("name", definition.name()).put("description", definition.description());
            function.set("parameters", objectMapper.readTree(definition.parametersJson()));
        }
        return tools;
    }

    /**
     * 发送请求。错误消息只报告错误类型或状态码，避免泄露密钥和对话内容。
     *
     * @param requestJson 包含模型名、消息和工具的请求正文
     * @return 模型服务返回的非空响应正文
     */
    private String Send(String requestJson) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(modelUrl))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json");
            if (apiKey != null) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofString(requestJson)).build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504) {
                throw new TemporaryModelFailure("模型服务暂时不可用，HTTP " + status, status != 429);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("模型服务请求失败，HTTP 状态码为 " + response.statusCode() + "。");
            }
            if (response.body().isBlank()) {
                throw new RejectedModelReply("模型服务返回了空响应。", null, null);
            }
            return response.body();
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("模型服务地址或密钥格式错误。");
        } catch (HttpTimeoutException exception) {
            throw new TemporaryModelFailure("模型服务请求超时。", true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模型服务请求被中断。");
        } catch (IOException exception) {
            throw new TemporaryModelFailure("模型连接异常。", true);
        }
    }

    /**
     * 确认助手已完整返回文本或工具调用，防止执行截断的指令。
     *
     * @param choice 模型返回的第一条候选回复
     * @return 可交给 Agent 的助手消息
     */
    private ChatMessage ReadMessage(JsonNode choice) {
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

        Set<String> callIds = new HashSet<>();
        List<ToolCall> calls = new ArrayList<>();
        // 先校验本轮的全部调用，确保每个工具结果都能关联到唯一的调用编号。
        for (JsonNode toolCall : toolCalls) {
            String callId = toolCall.path("id").stringValue("");
            JsonNode function = toolCall.path("function");
            if (callId.isBlank()
                    || !"function".equals(toolCall.path("type").stringValue(""))
                    || function.path("name").stringValue("").isBlank()
                    || !function.path("arguments").isString()) {
                throw new IllegalStateException("模型返回的工具调用格式错误。");
            }
            if (!callIds.add(callId)) {
                throw new IllegalStateException("模型返回了重复的工具调用编号。");
            }
            calls.add(new ToolCall(callId, function.get("name").stringValue(),
                    function.get("arguments").stringValue()));
        }
        return new ChatMessage("assistant", content.stringValue(null), calls, null);
    }

    /**
     * 判断模型返回的用量能否直接参与统计。
     *
     * @param tokenCount 模型返回的输入或输出 Token 数
     * @return 用量为可读的非负整数时返回 true
     */
    private boolean HasTokenCount(JsonNode tokenCount) {
        return tokenCount.isIntegralNumber() && tokenCount.canConvertToLong() && tokenCount.longValue() >= 0;
    }
}
