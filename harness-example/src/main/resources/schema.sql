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
