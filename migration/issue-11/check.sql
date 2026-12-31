-- 应用、调度器均暂停时执行。扩展表数应为 8，前两项任务计数必须为 0 才允许切换调度器。
SELECT COUNT(*) AS unfinished FROM agent_task
WHERE status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED');

SELECT COUNT(*) AS unsettled FROM agent_task_step WHERE status IN ('RUNNING', 'UNKNOWN');

SELECT COUNT(*) AS extension_tables FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name IN (
    'agent_model_capability','agent_task_stop','agent_connector','agent_file_version',
    'agent_task_file','agent_publication','agent_preference','agent_task_plan'
);

-- 原有模型无能力行时保持非流式，旧任务的检查点和归档会话都应与升级前一致。
SELECT COUNT(*) AS legacy_profiles FROM agent_model_profile p
LEFT JOIN agent_model_capability c ON p.profile_id = c.profile_id WHERE c.profile_id IS NULL;
SELECT COUNT(*) AS checkpoints FROM agent_task WHERE checkpoint_json IS NOT NULL;
SELECT COUNT(*) AS archived FROM agent_session_view WHERE archived;
SELECT COUNT(*) AS memories FROM agent_session WHERE long_memory != '';

-- 以下计数须为 0。恢复旧版时必须还原与旧应用对应的完整备份，不能让其领取新请求。
SELECT COUNT(*) AS incompatible_inflight FROM agent_task t
LEFT JOIN agent_task_stop s ON t.task_id = s.task_id
WHERE t.status NOT IN ('SUCCEEDED','FAILED','CANCELLED')
  AND (s.task_id IS NOT NULL OR JSON_CONTAINS_PATH(t.request_json, 'one', '$.options'));
SELECT COUNT(*) AS invalid_bindings FROM agent_task_file a
JOIN agent_task t ON a.task_id = t.task_id
JOIN agent_file_version f ON a.version_id = f.version_id
LEFT JOIN agent_session_owner o ON t.session_id = o.session_id
WHERE NOT (t.session_id <=> f.session_id) OR NOT (o.owner_id <=> f.owner_id) OR f.expired;
