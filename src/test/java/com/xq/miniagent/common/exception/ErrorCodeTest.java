package com.xq.miniagent.common.exception;

import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 检查公共和任务模块的错误码不会产生歧义。 */
class ErrorCodeTest {

    @Test
    @DisplayName("错误码全局唯一，失败均有中文说明和非成功 HTTP 状态")
    void rejectsAmbiguousCodes() {
        Set<Integer> codes = new HashSet<>();
        Stream<ErrorCode> existing = Stream.concat(Stream.of(CommonErrorCode.values()), Stream.of(TaskErrorCode.values()));
        Stream.concat(existing, Stream.of(WorkbenchErrorCode.values())).forEach(error -> {
            assertTrue(codes.add(error.getCode()), error::getMessage);
            assertFalse(error.getMessage().isBlank());
            assertTrue(error.getHttpStatus().isError());
        });
    }
}
