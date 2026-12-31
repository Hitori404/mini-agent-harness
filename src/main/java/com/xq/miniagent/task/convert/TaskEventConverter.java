package com.xq.miniagent.task.convert;

import com.xq.miniagent.task.mapper.TaskEventMapper;
import com.xq.miniagent.task.vo.TaskEventVO;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

/** 回放只转换已经保存的进度，不重新读取步骤或推算当时状态。 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface TaskEventConverter {

    /** 合并持久化的事件和已解码的可空用量。 */
    TaskEventVO toVO(TaskEventMapper.Row row, TaskEventVO.Usage usage);
}
