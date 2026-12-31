package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.task.convert.TaskEventConverter;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.mapper.TaskEventMapper;
import com.xq.miniagent.task.mapper.TaskEventMapper.Cursor;
import com.xq.miniagent.task.mapper.TaskEventMapper.Row;
import com.xq.miniagent.task.service.TaskEventService;
import com.xq.miniagent.task.vo.TaskEventVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/** 历史回放和实时接续使用相同的开区间查询，不在两者之间切换消息来源。 */
@Service
@RequiredArgsConstructor
public class TaskEventServiceImpl implements TaskEventService {
    private final TaskEventMapper events;
    private final TaskEventConverter converter;
    private final ObjectMapper mapper;

    /** {@inheritDoc} */
    @Override
    public long start(String taskId, String caller, String lastId) {
        Cursor cursor = owned(taskId, caller);
        if (lastId == null) {
            return 0;
        }
        if (!lastId.matches("[0-9]{1,19}")) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        long after = Long.parseLong(lastId);
        if (after > cursor.latest()) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        return after;
    }

    /** {@inheritDoc} 先读终态和上界再读明细，防止空页之后并发提交终态导致漏发最后一条。 */
    @Override
    public Batch read(String taskId, String caller, long after) {
        Cursor cursor = owned(taskId, caller);
        if (after >= cursor.latest()) {
            return new Batch(List.of(), cursor.terminal());
        }
        List<TaskEventVO> page = events.page(cursor.taskId(), caller, after).stream().map(this::toVO).toList();
        if (page.isEmpty()) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        return new Batch(page, cursor.terminal() && page.getLast().eventId() >= cursor.latest());
    }

    private Cursor owned(String taskId, String caller) {
        Cursor cursor = events.cursor(taskId, caller);
        if (cursor == null) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        return cursor;
    }

    private TaskEventVO toVO(Row row) {
        TaskEventVO.Usage usage = row.usageJson() == null ? null
                : mapper.readValue(row.usageJson(), TaskEventVO.Usage.class);
        return converter.toVO(row, usage);
    }
}
