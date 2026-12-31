package com.xq.miniagent.task.service;

import com.xq.miniagent.task.vo.TaskEventVO;

import java.util.List;

/** 只读订阅服务。游标和读取均按本次登录身份校验，不领取任务、不更新进度。 */
public interface TaskEventService {

    /** 先核实归属，再验证非负十进制游标，缺省从首条开始，超出已提交上限时报参数错误。 */
    long start(String taskId, String caller, String lastId);

    /** 按开区间返回已提交的一页，失权即终止读取。 */
    Batch read(String taskId, String caller, long after);

    /** events 按编号升序排列，end 表示发送完本页后可以关闭连接。 */
    record Batch(List<TaskEventVO> events, boolean end) {
    }
}
