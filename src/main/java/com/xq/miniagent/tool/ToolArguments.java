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

    /** 执行本轮第一项之前验证整批调用。无参数的本地工具也必须传入空对象。 */
    public void validate(ToolDefinition definition, String arguments) {
        check(parse(definition.parametersJson()), parse(arguments), 0);
    }

    private void check(JsonNode schema, JsonNode value, int depth) {
        if (depth > 20 || !schema.isObject() || !matchesType(schema.path("type").stringValue(""), value)
                || schema.has("enum") && !contains(schema.get("enum"), value)
                || schema.has("const") && !schema.get("const").equals(value)) {
            throw new ToolFailure("参数与工具定义不一致");
        }
        if (value.isObject()) {
            for (JsonNode field : schema.path("required")) {
                if (!value.has(field.stringValue(""))) {
                    throw new ToolFailure("工具缺少必填参数");
                }
            }
            JsonNode properties = schema.path("properties");
            for (String field : value.propertyNames()) {
                if (properties.has(field)) {
                    check(properties.get(field), value.get(field), depth + 1);
                } else if (schema.path("additionalProperties").isObject()) {
                    check(schema.get("additionalProperties"), value.get(field), depth + 1);
                } else if (!schema.path("additionalProperties").booleanValue(true)) {
                    throw new ToolFailure("工具包含未声明参数");
                }
            }
        } else if (value.isArray() && schema.has("items")) {
            for (JsonNode item : value) {
                check(schema.get("items"), item, depth + 1);
            }
        }
        if (value.isString() && (value.stringValue().length() > schema.path("maxLength").intValue(Integer.MAX_VALUE)
                || value.stringValue().length() < schema.path("minLength").intValue(0))
                || value.isNumber() && (value.doubleValue() < schema.path("minimum").doubleValue(-Double.MAX_VALUE)
                || value.doubleValue() > schema.path("maximum").doubleValue(Double.MAX_VALUE))) {
            throw new ToolFailure("工具参数超出范围");
        }
    }

    private boolean matchesType(String type, JsonNode node) {
        return switch (type) {
            case "" -> true;
            case "object" -> node.isObject();
            case "array" -> node.isArray();
            case "string" -> node.isString();
            case "integer" -> node.isIntegralNumber();
            case "number" -> node.isNumber();
            case "boolean" -> node.isBoolean();
            case "null" -> node.isNull();
            default -> false;
        };
    }

    private boolean contains(JsonNode values, JsonNode value) {
        for (JsonNode item : values) {
            if (item.equals(value)) {
                return true;
            }
        }
        return false;
    }
}
