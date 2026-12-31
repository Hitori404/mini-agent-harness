-- 单例行是受理和切换的共同锁。重启不能覆盖上次选择，启动配置无需复制密钥。
CREATE TABLE IF NOT EXISTS agent_model_state (
    singleton TINYINT PRIMARY KEY,
    active_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

INSERT INTO agent_model_state (singleton, active_id) VALUES (1, 'startup')
ON DUPLICATE KEY UPDATE singleton = singleton;

CREATE TABLE IF NOT EXISTS agent_model_profile (
    profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    display_name VARCHAR(80) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    model_name VARCHAR(256) NOT NULL,
    context_tokens INT NOT NULL,
    encrypted_key TEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 存量会话无需回填。仅记录最近受理的目标摘要，不复制凭据、消息或检查点。
CREATE TABLE IF NOT EXISTS agent_session_view (
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    title VARCHAR(120),
    pinned BOOLEAN NOT NULL DEFAULT FALSE,
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    endpoint_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_session (
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    summary MEDIUMTEXT NOT NULL,
    long_memory MEDIUMTEXT NOT NULL,
    compressed_through BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_turn (
    turn_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    trace_id VARCHAR(36) NOT NULL UNIQUE,
    question MEDIUMTEXT NOT NULL,
    answer MEDIUMTEXT NOT NULL,
    steps MEDIUMTEXT NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    estimated BOOLEAN NOT NULL,
    cost DECIMAL(32, 14),
    created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    INDEX agent_turn_history (session_id, turn_id),
    FOREIGN KEY (session_id) REFERENCES agent_session(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_session_owner (
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    submission_trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sequence_no BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    request_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL,
    phase VARCHAR(16) NOT NULL DEFAULT 'PREPARE',
    started BOOLEAN NOT NULL DEFAULT FALSE,
    checkpoint_json JSON,
    result_json JSON,
    unconfirmed_cost BOOLEAN NOT NULL DEFAULT FALSE,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    turn_id BIGINT UNIQUE,
    error_message VARCHAR(256),
    failure_kind VARCHAR(24),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY task_idempotency (session_id, idempotency_key),
    UNIQUE KEY task_sequence (session_id, sequence_no),
    INDEX task_due (status, next_retry_at),
    FOREIGN KEY (turn_id) REFERENCES agent_turn(turn_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_session_queue (
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    next_sequence BIGINT NOT NULL DEFAULT 1,
    head_task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    FOREIGN KEY (head_task_id) REFERENCES agent_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 只新增绑定表，存量队列首次领取时才建绑定。创建响应丢失时保留 ticket，禁止再次创建。
CREATE TABLE IF NOT EXISTS agent_session_sandbox (
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ticket CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    sandbox_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin UNIQUE,
    state VARCHAR(16) NOT NULL,
    write_task CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    write_operation VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    write_attempt INT,
    FOREIGN KEY (session_id) REFERENCES agent_session_queue(session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_step (
    step_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    round_no INT NOT NULL,
    step_type VARCHAR(16) NOT NULL,
    step_no INT NOT NULL,
    attempt_no INT NOT NULL,
    operation_id VARCHAR(64),
    call_id TEXT,
    status VARCHAR(24) NOT NULL,
    request_json JSON NOT NULL,
    result_json JSON,
    input_tokens BIGINT,
    output_tokens BIGINT,
    estimated BOOLEAN,
    unconfirmed_cost BOOLEAN NOT NULL DEFAULT FALSE,
    started_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    finished_at DATETIME(6),
    decision VARCHAR(16),
    resolution_reason TEXT,
    resolved_at DATETIME(6),
    UNIQUE KEY step_attempt (task_id, step_no, attempt_no),
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 单独建表，已有任务不需要改列、重写检查点或补造历史。事件编号随业务事务一起回滚。
CREATE TABLE IF NOT EXISTS agent_task_policy (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    submitted_by VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    approval_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    approval_timeout_micros BIGINT,
    last_event_id BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 待批时还没有步骤行。仅保存摘要与校验值，详情由原检查点和已验证的会话文件生成。
CREATE TABLE IF NOT EXISTS agent_task_approval (
    request_no BIGINT AUTO_INCREMENT PRIMARY KEY,
    approval_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    round_no INT NOT NULL,
    step_no INT NOT NULL,
    attempt_no INT NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    summary VARCHAR(128) NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    approval_status VARCHAR(16) NOT NULL DEFAULT 'WAITING',
    requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    deadline DATETIME(6) NOT NULL,
    decision VARCHAR(16),
    decided_by VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    reason TEXT,
    decided_at DATETIME(6),
    invalidated_at DATETIME(6),
    invalid_reason VARCHAR(128),
    waiting_task CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (IF(approval_status = 'WAITING', task_id, NULL)) STORED UNIQUE,
    INDEX approval_history (task_id, request_no),
    INDEX approval_expiry (approval_status, deadline),
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_event (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    status VARCHAR(16) NOT NULL,
    message VARCHAR(160) NOT NULL,
    round_no INT,
    step_no INT,
    attempt_no INT,
    tool_name VARCHAR(64),
    approval_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    duration_ms BIGINT,
    usage_json JSON,
    PRIMARY KEY (task_id, event_id),
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 旧配置无扩展记录，继续使用原模型协议。停止意图与部分正文不写入成功问答。
CREATE TABLE IF NOT EXISTS agent_model_capability (
    profile_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    streaming BOOLEAN NOT NULL,
    tools BOOLEAN NOT NULL,
    images BOOLEAN NOT NULL,
    files BOOLEAN NOT NULL,
    FOREIGN KEY (profile_id) REFERENCES agent_model_profile(profile_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_stop (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    partial_reply MEDIUMTEXT,
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 服务标识永久不复用，修改配置时换版。任务只携带当时选择的版本号。
CREATE TABLE IF NOT EXISTS agent_connector (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    revision CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    display_name VARCHAR(80) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    encrypted_key TEXT,
    timeout_ms INT NOT NULL,
    allowed_names JSON NOT NULL,
    enabled BOOLEAN NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 不可变版本从暂存到归属只允许单向转换。文件名只用于展示，从不拼接到宿主路径。
CREATE TABLE IF NOT EXISTS agent_file_version (
    version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    session_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    display_name VARCHAR(180) NOT NULL,
    size_bytes INT NOT NULL,
    digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expired BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX version_owner (owner_id, session_id, created_at),
    INDEX version_cleanup (session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_file (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(8) NOT NULL,
    position_no INT NOT NULL,
    PRIMARY KEY (task_id, version_id),
    UNIQUE KEY task_file_position (task_id, purpose, position_no),
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id) ON DELETE CASCADE,
    FOREIGN KEY (version_id) REFERENCES agent_file_version(version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 发布回执和任务输出引用一起提交，重启时按操作与尝试查找，禁止重跑已发布分析。
CREATE TABLE IF NOT EXISTS agent_publication (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_no INT NOT NULL,
    receipt TEXT NOT NULL,
    PRIMARY KEY (task_id, operation_id, attempt_no),
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_preference (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    keyword VARCHAR(80) NOT NULL,
    content VARCHAR(500) NOT NULL,
    enabled BOOLEAN NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    INDEX preference_owner(owner_id, enabled, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_plan (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    items JSON NOT NULL,
    FOREIGN KEY (task_id) REFERENCES agent_task(task_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
