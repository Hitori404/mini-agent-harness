package com.xq.miniagent.model;

import com.xq.miniagent.tool.ToolArguments;
import com.xq.miniagent.tool.ToolFailure;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.TreeMap;
import java.util.function.Consumer;

/** 每次请求独占的 Chat Completions 解码器。仅投递可见正文，工具参数留到整轮结束后校验。 */
final class StreamingReply {
    private static final int MAX_CHARACTERS = 8 * 1024 * 1024;
    private final ObjectMapper mapper;
    private final Consumer<String> visible;
    private final StringBuilder content = new StringBuilder();
    private final TreeMap<Integer, Call> calls = new TreeMap<>();
    private JsonNode usage;
    private String finish;
    private int remaining = MAX_CHARACTERS;

    StreamingReply(ObjectMapper mapper, Consumer<String> visible) {
        this.mapper = mapper;
        this.visible = visible;
    }

    String read(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
        StringBuilder data = new StringBuilder();
        try {
            for (String line = line(reader); line != null; line = line(reader)) {
                if (line.startsWith("data:")) {
                    data.append(line.substring(5)).append('\n');
                } else if (line.isEmpty() && !data.isEmpty()) {
                    String event = data.toString().strip();
                    data.setLength(0);
                    if ("[DONE]".equals(event)) {
                        return complete();
                    }
                    if (!event.isEmpty()) {
                        accept(mapper.readTree(event));
                    }
                }
            }
        } catch (JacksonException | ToolFailure invalid) {
            throw rejected();
        }
        throw new TemporaryModelFailure("答复流缺少结束信号。", true);
    }

    // 在读满一整行之前限制总量，避免无换行的响应占满内存。
    private String line(BufferedReader reader) throws IOException {
        StringBuilder value = new StringBuilder();
        for (int ch = reader.read(); ch != -1; ch = reader.read()) {
            if (--remaining < 0) {
                throw rejected();
            }
            if (ch == '\n' || ch == '\r') {
                if (ch == '\r') {
                    reader.mark(1);
                    if (reader.read() != '\n') {
                        reader.reset();
                    }
                }
                return value.toString();
            }
            value.append((char) ch);
        }
        return value.isEmpty() ? null : value.toString();
    }

    private void accept(JsonNode event) {
        if (event.hasNonNull("error") || !event.path("choices").isArray()) {
            throw rejected();
        }
        if (event.hasNonNull("usage")) {
            usage = event.get("usage");
        }
        for (JsonNode choice : event.path("choices")) {
            if (choice.path("index").asInt(0) != 0) {
                continue;
            }
            if (finish != null || !choice.path("delta").isObject()) {
                throw rejected();
            }
            JsonNode delta = choice.path("delta");
            if (delta.hasNonNull("role") && !"assistant".equals(delta.path("role").stringValue())) {
                throw rejected();
            }
            String part = string(delta, "content");
            if (!part.isEmpty()) {
                content.append(part);
                visible.accept(part);
            }
            if (delta.hasNonNull("tool_calls")) {
                addCalls(delta.get("tool_calls"));
            }
            if (choice.hasNonNull("finish_reason")) {
                finish = string(choice, "finish_reason");
            }
        }
    }

    private void addCalls(JsonNode fragments) {
        if (!fragments.isArray()) {
            throw rejected();
        }
        for (JsonNode fragment : fragments) {
            JsonNode index = fragment.path("index");
            if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                    || index.intValue() >= 128) {
                throw rejected();
            }
            Call call = calls.computeIfAbsent(index.intValue(), ignored -> new Call());
            call.id.append(string(fragment, "id"));
            if (fragment.hasNonNull("type")) {
                if (!"function".equals(string(fragment, "type"))) {
                    throw rejected();
                }
                call.function = true;
            }
            JsonNode function = fragment.path("function");
            call.name.append(string(function, "name"));
            call.arguments.append(string(function, "arguments"));
        }
    }

    private String string(JsonNode node, String key) {
        if (!node.hasNonNull(key)) {
            return "";
        }
        if (!node.get(key).isString()) {
            throw rejected();
        }
        return node.get(key).stringValue();
    }

    private String complete() {
        if (!(calls.isEmpty() ? "stop" : "tool_calls").equals(finish)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            throw rejected();
        }
        ObjectNode root = mapper.createObjectNode();
        root.set("usage", usage);
        ObjectNode choice = root.putArray("choices").addObject().put("finish_reason", finish);
        ObjectNode message = choice.putObject("message").put("role", "assistant").put("content", content.toString());
        ArrayNode items = message.putArray("tool_calls");
        for (int i = 0; i < calls.size(); i++) {
            Call call = calls.get(i);
            if (call == null || !call.function) {
                throw rejected();
            }
            new ToolArguments(mapper).parse(call.arguments.toString());
            items.addObject().put("id", call.id.toString()).put("type", "function")
                    .putObject("function").put("name", call.name.toString()).put("arguments", call.arguments.toString());
        }
        return mapper.writeValueAsString(root);
    }

    private RejectedModelReply rejected() {
        return new RejectedModelReply("模型增量不完整或被截断。", tokens("prompt_tokens"), tokens("completion_tokens"));
    }

    private Long tokens(String key) {
        JsonNode count = usage == null ? null : usage.get(key);
        return count != null && count.isIntegralNumber() && count.canConvertToLong() && count.longValue() >= 0
                ? count.longValue() : null;
    }

    /** 同一索引的工具分片，不跨请求复用。 */
    private static final class Call {
        private final StringBuilder id = new StringBuilder();
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();
        private boolean function;
    }
}
