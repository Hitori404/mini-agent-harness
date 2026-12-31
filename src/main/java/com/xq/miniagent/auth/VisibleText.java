package com.xq.miniagent.auth;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 每次模型尝试独立过滤，当前片末可能构成敏感串的前缀必须等下一片确定安全后才能输出。 */
public final class VisibleText {
    private static final List<String> FORBIDDEN = List.of("authorization", "x-api-key", "api-key",
            "mcp-session-id", "bearer ", "<think", "<reasoning", "\\u", "\\x");
    private final List<String> secrets = new ArrayList<>();
    private String pending = "";

    VisibleText(Iterable<String> callers, Iterable<String> protectedValues, ObjectMapper json) {
        for (Iterable<String> group : List.of(callers, protectedValues)) {
            for (String secret : group) {
                if (!secret.isBlank()) {
                    String value = secret;
                    for (int i = 0; i <= 2; i++) {
                        secrets.add(value);
                        String quoted = json.writeValueAsString(value);
                        if (quoted.length() == value.length() + 2) {
                            break;
                        }
                        value = quoted.substring(1, quoted.length() - 1);
                    }
                }
            }
        }
    }

    /** 返回本次可见增量，遇到凭据、推理标签、二次转义或非法字符时整次拒收。 */
    public String accept(String part) {
        String text = pending + part;
        int keep = suffix(text, secrets);
        keep = Math.max(keep, suffix(text.toLowerCase(Locale.ROOT), FORBIDDEN));
        if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
            keep = Math.max(keep, 1);
        }
        pending = text.substring(text.length() - keep);
        String safe = text.substring(0, text.length() - keep);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(safe)) {
            throw new IllegalArgumentException("模型正文含有不完整的字符。");
        }
        return safe;
    }

    /** 仅正常收尾时放出未形成敏感串的尾缀，断流和停止不得调用。 */
    public String finish() {
        String last = pending;
        pending = "";
        return last;
    }

    private int suffix(String text, List<String> words) {
        int keep = 0;
        for (String word : words) {
            if (text.contains(word)) {
                throw new IllegalArgumentException("模型返回了不可显示的内容。");
            }
            for (int size = Math.min(text.length(), word.length() - 1); size > keep; size--) {
                if (text.regionMatches(text.length() - size, word, 0, size)) {
                    keep = size;
                    break;
                }
            }
        }
        return keep;
    }
}
