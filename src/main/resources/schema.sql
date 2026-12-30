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
