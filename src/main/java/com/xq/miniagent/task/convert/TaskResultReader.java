package com.xq.miniagent.task.convert;

import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.vo.TaskResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 根据已提交的任务状态解码历史结果，忽略不属于公开协议的存储字段。 */
@Component
@RequiredArgsConstructor
public class TaskResultReader {
    private final ObjectMapper mapper;

    /** 返回允许展示的回答或用量。没有结果时返回空，损坏的已存结果交给异常边界处理。 */
    public TaskResultVO read(TaskRecord task) {
        if (task.resultJson() == null) {
            return null;
        }
        if ("SUCCEEDED".equals(task.status())) {
            return mapper.readValue(task.resultJson(), TaskResultVO.Answer.class);
        }
        return mapper.readValue(task.resultJson(), TaskResultVO.Usage.class);
    }
}
