package com.xq.miniagent.model;

import com.xq.miniagent.tool.ToolDefinition;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 复用一个 HTTP 客户端调用 Chat Completions，负责鉴权、超时和可重试故障分类。 */
@Component
public class OpenAiChatModel implements ChatModel, AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final int TOO_MANY_REQUESTS = 429;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(408, TOO_MANY_REQUESTS, 500, 502, 503, 504);
    private final ChatCompletionsCodec codec;
    private final ObjectMapper mapper;
    private final String modelUrl;
    private final String modelName;
    private final String apiKey;
    private final HttpClient httpClient;

    /**
     * 为单任务执行器构造不发送鉴权头的客户端，使用启动方提供的地址和模型名。
     * @param mapper 本次执行器使用的 JSON 转换器
     * @param modelUrl 受信任模型或代理的完整地址
     * @param modelName 本次调用的模型名称
     * @return 由执行器在任务退出时关闭的模型客户端
     */
    public static OpenAiChatModel ForExecutor(ObjectMapper mapper, String modelUrl, String modelName) {
        return new OpenAiChatModel(mapper, modelUrl, modelName, null);
    }

    /**
     * 保存模型配置并创建可复用的 HTTP 客户端，直接构造的实例由调用方负责关闭。
     * @param objectMapper 用于读写 JSON 的转换器
     * @param modelUrl 模型接口的完整地址
     * @param modelName 模型服务识别的模型名称
     * @param apiKey 模型服务的访问密钥，仅独立执行器传入 null
     */
    public OpenAiChatModel(ObjectMapper objectMapper,
                           @Value("${agent.model.url}") String modelUrl,
                           @Value("${agent.model.name}") String modelName,
                           @Value("${agent.model.api-key}") String apiKey) {
        this.mapper = objectMapper;
        this.codec = new ChatCompletionsCodec(objectMapper);
        this.modelUrl = modelUrl;
        this.modelName = modelName;
        this.apiKey = apiKey;
        this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }

    /**
     * 将消息和本轮可用工具发给模型，只读取第一条候选回复。
     * @param messages 按对话顺序排列的消息
     * @param tools 可用工具定义，空列表表示本轮不提供工具
     * @return 助手消息和本轮 Token 用量
     * @throws TemporaryModelFailure 连接、超时或指定临时状态允许调用方安排重试
     * @throws RejectedModelReply 成功响应无法作为下一步输入，异常保留可用的计费数据
     * @throws IllegalStateException 配置不完整、请求被中断或服务明确拒绝请求
     */
    @Override
    public ModelReply Chat(List<ChatMessage> messages, List<ToolDefinition> tools) {
        if (modelUrl.isBlank() || modelName.isBlank() || (apiKey != null && apiKey.isBlank())) {
            throw new IllegalStateException("请配置 AGENT_MODEL_URL、AGENT_MODEL_NAME 和 AGENT_MODEL_API_KEY。");
        }
        String requestJson = codec.encode(modelName, messages, tools);
        String responseJson = send(requestJson);
        return codec.decode(requestJson, responseJson);
    }

    /**
     * 以一次请求读取增量或同次请求的普通 JSON。回调只接受正文，外层负责敏感前缀过滤。
     * @throws RejectedModelReply 协议或工具参数无效
     * @throws TemporaryModelFailure 超时或断流，可能已计费
     */
    public ModelReply stream(List<ChatMessage> messages, List<ToolDefinition> tools, Consumer<String> visible) {
        return complete(messages, tools, List.of(), visible);
    }

    /** 将本次授权的原件仅写入当前用户消息。回调为空时保持整包协议。 */
    public ModelReply complete(List<ChatMessage> messages, List<ToolDefinition> tools, List<ModelFile> files,
                               Consumer<String> visible) {
        ObjectNode payload = (ObjectNode) mapper.readTree(codec.encode(modelName, messages, tools));
        if (!files.isEmpty()) {
            addFiles((ArrayNode) payload.get("messages"), files);
        }
        if (visible == null) {
            String encoded = mapper.writeValueAsString(payload);
            return codec.decode(encoded, send(encoded, !files.isEmpty()));
        }
        payload.put("stream", true).putObject("stream_options").put("include_usage", true);
        String json = mapper.writeValueAsString(payload);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(modelUrl)).timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json").header("Accept", "text/event-stream, application/json");
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofString(json)).build();
        // ofInputStream 收到响应头就返回。对后续读取也实施总超时，关闭响应体以释放连接。
        try (ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory())) {
            Thread owner = Thread.currentThread();
            ScheduledFuture<?> timeout = timer.schedule(owner::interrupt, REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            try {
                HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
                return receive(response, json, visible, !files.isEmpty());
            } finally {
                if (!timeout.cancel(false)) {
                    Thread.interrupted();
                }
            }
        } catch (InterruptedException | IOException failure) {
            throw new TemporaryModelFailure("模型连接中断。", true, failure);
        }
    }

    private void addFiles(ArrayNode messages, List<ModelFile> files) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            ObjectNode message = (ObjectNode) messages.get(i);
            if (!"user".equals(message.path("role").stringValue())) {
                continue;
            }
            String text = message.path("content").stringValue();
            ArrayNode content = message.putArray("content");
            content.addObject().put("type", "text").put("text", text);
            for (ModelFile file : files) {
                String data = "data:" + file.type() + ";base64," + Base64.getEncoder().encodeToString(file.data());
                content.addObject().put("type", "text").put("text", "原件版本 " + file.id() + " · " + file.name());
                if (file.type().startsWith("image/")) {
                    content.addObject().put("type", "image_url").putObject("image_url").put("url", data);
                } else {
                    content.addObject().put("type", "file").putObject("file").put("filename", file.name())
                            .put("file_data", data);
                }
            }
            return;
        }
        throw new IllegalStateException("未找到可附加原件的用户消息。");
    }

    private ModelReply receive(HttpResponse<InputStream> response, String json, Consumer<String> visible, boolean attached)
            throws IOException {
        try (InputStream input = response.body()) {
            int status = response.statusCode();
            if (RETRYABLE_STATUSES.contains(status)) {
                throw new TemporaryModelFailure("模型服务暂时不可用，HTTP " + status, status != TOO_MANY_REQUESTS);
            }
            if (status < 200 || status >= 300) {
                if (attached) {
                    throw new RejectedModelReply("模型服务拒收附件。", 0L, 0L);
                }
                throw new StreamRefused();
            }
            String type = response.headers().firstValue("Content-Type").orElse("");
            if (type.regionMatches(true, 0, "text/event-stream", 0, "text/event-stream".length())) {
                return codec.decode(json, new StreamingReply(mapper, visible).read(input));
            }
            int limit = 8 * 1024 * 1024;
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new RejectedModelReply("模型响应过大。", null, null);
            }
            return codec.decode(json, StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        }
    }

    /** 显式拒绝时不切换模式重新发送，交给调用方提示检查模型配置。 */
    public static final class StreamRefused extends IllegalStateException {
    }

    /** 根据编码后的消息和工具定义估算输入 Token 数，不发起网络请求。 */
    @Override
    public long EstimateInput(List<ChatMessage> messages, List<ToolDefinition> definitions) {
        return codec.estimateInput(messages, definitions);
    }

    /** Spring 销毁组件或独立调用方退出时，等待已发出的请求结束并释放客户端资源。 */
    @PreDestroy
    @Override
    public void close() {
        httpClient.close();
    }

    /** HTTP 错误只提供状态码或故障分类，不将鉴权头、模型地址和响应正文带给调用者。 */
    private String send(String requestJson) {
        return send(requestJson, false);
    }

    private String send(String requestJson, boolean attached) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(modelUrl))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json");
            if (apiKey != null) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofString(requestJson)).build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (attached && response.statusCode() >= 400 && !RETRYABLE_STATUSES.contains(response.statusCode())) {
                throw new RejectedModelReply("模型服务拒收附件。", 0L, 0L);
            }
            return requireBody(response);
        } catch (IllegalArgumentException exception) {
            // URI 与请求头的底层异常可能原样引用密钥，不能将其串联到上层异常。
            throw new IllegalStateException("模型服务地址或密钥格式错误。");
        } catch (HttpTimeoutException exception) {
            throw new TemporaryModelFailure("模型服务请求超时。", true, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模型服务请求被中断。", exception);
        } catch (IOException exception) {
            throw new TemporaryModelFailure("模型连接异常。", true, exception);
        }
    }

    /** 仅明确限流可排除计费风险，其余可重试错误保留本次尝试的未确认费用标记。 */
    private String requireBody(HttpResponse<String> response) {
        int status = response.statusCode();
        if (RETRYABLE_STATUSES.contains(status)) {
            throw new TemporaryModelFailure("模型服务暂时不可用，HTTP " + status, status != TOO_MANY_REQUESTS);
        }
        if (status < 200 || status >= 300) {
            throw new IllegalStateException("模型服务请求失败，HTTP 状态码为 " + status + "。");
        }
        if (response.body().isBlank()) {
            throw new RejectedModelReply("模型服务返回了空响应。", null, null);
        }
        return response.body();
    }
}
