package com.xq.miniagent.session.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 会话最新提交的记忆，只在存储层使用。 */
@Getter
@Setter
@TableName("agent_session")
public class SessionEntity {

    /** 区分大小写的会话编号，由调用方指定。 */
    @TableId(value = "session_id", type = IdType.INPUT)
    private String sessionId;

    /** 早期问答摘要，尚未压缩时为空字符串。 */
    private String summary;

    /** 已保存的长期记忆，无内容时为空字符串。 */
    private String longMemory;

    /** 已压缩的最后一条问答编号，初始为零。 */
    private long compressedThrough;
}
