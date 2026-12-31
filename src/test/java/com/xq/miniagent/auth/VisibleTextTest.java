package com.xq.miniagent.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 边界分片不会泄露凭据前缀。 */
@DisplayName("答复安全检查")
class VisibleTextTest {
    @Test
    @DisplayName("每个分片位置都保留密钥或认证头前缀，识别嵌套转义")
    void protectsEveryBoundary() {
        for (String sensitive : List.of("fake-private", "x-Api-Key", "Authorization", "\\u", "<think")) {
            for (int split = 1; split < sensitive.length(); split++) {
                VisibleText filter = new VisibleText(List.of("fake-private"), List.of(), new ObjectMapper());
                assertEquals("结果", filter.accept("结果" + sensitive.substring(0, split)));
                String rest = sensitive.substring(split);
                assertThrows(IllegalArgumentException.class, () -> filter.accept(rest));
            }
        }
    }
}
