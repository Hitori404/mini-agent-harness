package com.xq.miniagent.tool;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 提供本地和远端工具共用的参数解析，以及内置工具的字符串参数定义。 */
public final class ToolArguments {

    private final ObjectMapper objectMapper;

    /** 使用应用的 objectMapper 处理 JSON。 */
    public ToolArguments(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 为内置工具生成参数定义。
     *
     * @param fields 所有必填字符串的名称
     * @return 禁止额外参数的对象定义
     */
    ObjectNode localSchema(String... fields) {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        ObjectNode properties = schema.putObject("properties");
        ArrayNode required = schema.putArray("required");
        // 将字段同时加入类型声明和必填列表，供模型和执行入口使用。
        for (String field : fields) {
            properties.putObject(field).put("type", "string");
            required.add(field);
        }
        return schema;
    }

    /**
     * 解析单个 JSON 对象，拒绝重复字段和对象后的多余内容。
     *
     * @param arguments 模型给出的 JSON 字符串
     * @return 工具参数对象
     * @throws ToolFailure 输入为空、格式错误或不是单个对象时抛出，消息不含原始参数
     */
    public ObjectNode parse(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            throw new ToolFailure("工具参数不能为空，无参数时请传 {}");
        }
        try {
            JsonNode parameters = objectMapper.reader(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(arguments);
            if (parameters instanceof ObjectNode object) {
                return object;
            }
        } catch (JacksonException exception) {
            throw new ToolFailure("工具参数不是有效的 JSON，请检查格式和重复字段");
        }
        throw new ToolFailure("工具参数必须是 JSON 对象");
    }
}
