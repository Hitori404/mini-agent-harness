# mini-agent-harness

Java 21 单 Agent 执行框架。根工程打包一个 Spring Boot 应用，提供 HTTP 入口、Chat Completions 客户端、MySQL 存储、文件工具与可选的 MCP 服务。

## 构建与直接调用

```powershell
.\mvnw.cmd package
```

单独的核心 JAR 已停止交付。项目内仍可实现 `ChatModel`、`SessionStore` 和 `RunResourceProvider`，再创建 [ReActAgent](src/main/java/com/xq/miniagent/agent/ReActAgent.java)。[AgentRunTest](src/test/java/com/xq/miniagent/agent/AgentRunTest.java) 演示了内存会话、自定义模型和工具。

原来的 `com.xq.miniagent.core` 和 `example` 前缀已移除。启动类和配置类位于根包，接口与实现按功能放在一起。迁移项目内 Java 调用时可使用以下导入。

```java
import com.xq.miniagent.agent.*;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import java.util.UUID;

// 在方法中使用调用方提供的 chatModel、sessionStore 和 resourceProvider。
AgentOptions options = new AgentOptions(8192, null, null);
Agent agent = new ReActAgent(chatModel, sessionStore, resourceProvider, options);
AgentRequest request = new AgentRequest("study", "现在几点？", null);
AgentResult result = agent.Run(request, UUID.randomUUID().toString());
```

同一应用共享一个 Agent 实例，按 `sessionId` 继续对话。一次任务最多进行 8 个模型轮次，最后一轮只接受最终回答。同一轮可以有多次请求尝试。每个工具调用按编号接收一个结果，明确的工具失败也会交给模型。任务成功时一起保存记忆和问答。已完成的文件或远程操作不会随数据库事务回滚。

自定义工具通过 `Tool.Definition()` 提供名称、用途和参数结构，通过 `Execute(argumentsJson)` 返回文本。可向模型反馈的参数或操作错误请抛出 `ToolFailure`。其他程序异常将终止任务。

## 单独执行一项任务

同一 JAR 加上 `--executor` 后从标准输入接收一个 UTF-8 JSON 对象，读到 EOF 后运行，标准输出只写一个 JSON 对象。此入口供可信启动程序使用，不启动 Spring、HTTP 服务、调度器或数据库连接。它在当前进程权限下运行，本身不提供虚拟机隔离。

在 PowerShell 中把模型地址指向无密钥的测试服务或已授权代理。执行器忽略应用的模型密钥和工作区配置，启动者应只向进程提供本次任务所需的环境变量。

```powershell
$env:EXECUTOR_MODEL_URL = Read-Host '模型测试服务完整 URL'
$env:EXECUTOR_MODEL_NAME = 'script'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
'{"taskId":"task-1","traceId":"req-1","request":{"sessionId":"demo","message":"现在几点？"},"tools":["current_time"]}' | java -jar target/mini-agent-harness-0.0.1-SNAPSHOT.jar --executor
```

- `taskId`、`traceId`、`request` 必填。可提供 `options`（含 `contextTokens` 和可选单价）、`memory` 和 `recent`（已按顺序筛选的未压缩问答）。指定 `request.skill` 时一同传入 `skillText` 正文，最多 16 KiB。
- 未指定工具时没有可用工具。本地 `tools` 只支持 `current_time`。需要远端工具时设置 `EXECUTOR_MCP_URL`。由可信启动方核对该服务的原名和参数定义，用 `mcpTools` 仅传入获准的定义，例如 `[{"name":"note.read","description":"读取笔记","parametersJson":"{\"type\":\"object\"}"}]`。执行器只调用指定的原名，不请求完整目录。服务端仍应限制本次任务的权限。
- 退出码 0 时 `phase` 为 `FINISH`，`result` 包含回答、步骤和用量，`memory` 是待提交记忆。执行器不写问答。失败退出码为 1，返回错误类型、阶段及已有的步骤位置。外部操作可能已生效，不能依据退出码直接重放。
- [ExecutorTask](src/main/java/com/xq/miniagent/executor/ExecutorTask.java) 可用调用方持有的 `CheckpointStore` 继续同一任务。命令行模式的检查点仅保存在本次进程内。独立验证见 [ExecutorTest](src/test/java/com/xq/miniagent/ExecutorTest.java)。

## 启动示例

准备 MySQL 8.0.19 或更新版本。首次使用先在 MySQL 创建数据库。应用启动时执行[建表脚本](src/main/resources/schema.sql)，连接账户需有建表、外键、查询、插入和更新权限。

```sql
CREATE DATABASE IF NOT EXISTS mini_agent_harness CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

在仓库根目录的 PowerShell 设置本次进程的连接参数。默认连接本机 3306，模型地址需包含完整的 Chat Completions 路径。

```powershell
$env:AGENT_DB_URL = 'jdbc:mysql://127.0.0.1:3306/mini_agent_harness'
$env:AGENT_DB_USERNAME = Read-Host 'MySQL 用户名'
$env:AGENT_DB_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'MySQL 密码' -AsSecureString)).Password
$env:AGENT_MODEL_URL = Read-Host '模型完整 URL'
$env:AGENT_MODEL_NAME = Read-Host '模型名'
$aliceKey = [System.Net.NetworkCredential]::new('', (Read-Host 'alice 的独立密钥' -AsSecureString)).Password
$bobKey = [System.Net.NetworkCredential]::new('', (Read-Host 'bob 的独立密钥' -AsSecureString)).Password
$env:AGENT_CALLERS = "alice=$aliceKey,bob=$bobKey"
$env:AGENT_ADMIN_KEY = [System.Net.NetworkCredential]::new('', (Read-Host '不同的管理密钥' -AsSecureString)).Password
$env:AGENT_MODEL_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host '模型密钥' -AsSecureString)).Password
.\mvnw.cmd package
java -jar target/mini-agent-harness-0.0.1-SNAPSHOT.jar
```

在另一个终端调用本机服务。

```powershell
$key = [System.Net.NetworkCredential]::new('', (Read-Host 'alice 的独立密钥' -AsSecureString)).Password
$headers = @{'X-API-Key'=$key; 'Idempotency-Key'=[guid]::NewGuid().ToString()}
$body = @{sessionId='study'; message='请调用时间工具告诉我现在几点'} | ConvertTo-Json
Invoke-RestMethod -Method Post -Headers $headers -Uri 'http://127.0.0.1:8080/agent/run' -ContentType 'application/json' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

- 可用 `AGENT_MCP_URL` 配置一个 HTTP MCP 服务。留空时仅启用内置时间、读文件和写文件工具。
- `AGENT_WORKSPACE` 默认是 `./.mini-agent/workspace`。可选的 `skill` 请求字段指定共享的 `skills/<skill>/SKILL.md`。会话文件分目录存放。
- `AGENT_CONTEXT_TOKENS` 默认 8192。按每百万 Token 设置 `AGENT_INPUT_PRICE` 和 `AGENT_OUTPUT_PRICE`，缺少任一单价时费用返回 `null`。
- 服务默认只监听本机。`sessionId` 区分大小写，同一标识可继续对话。原 H2 文件不会自动导入 MySQL。

## 会话归属与旧库升级

同一数据库只运行一个应用进程。通过 `AGENT_CALLERS` 配置一个或多个调用者，格式为 `编号=密钥`，用英文逗号分隔。编号为 1 至 64 个字母、数字、下划线或连字符，区分大小写。每人使用不同的高强度随机密钥，只使用可见 ASCII 字符并避开逗号。更换密钥时保持编号不变，不能把原编号再分配给另一人。管理密钥只用于人工核实。

**升级时必须设置新的个人密钥。** 原 `AGENT_API_KEY` 不再提供访问权限，不能沿用共享密钥作为个人或管理密钥。没有配置个人密钥时，普通接口返回 401，队列不会派发。客户端仍然使用 `X-API-Key`，请求正文无需增加身份字段。

新会话在首次受理成功时绑定调用者。查询、提交和取消别人的任务返回 404，查询别人的历史返回空列表。管理员的核实接口沿用独立凭据。该约束适用于 HTTP 服务，只有受信任的应用代码才能直接使用 Java 接口和工作区。

已有问答、任务、队列或会话文件的旧会话不能由请求自动认领。启动时会新建 `agent_session_owner` 表，未分配或调用者已停用的任务暂停调度。升级时先停止旧进程，备份数据库与工作区。可先用 `--agent.scheduling=false` 启动新版完成建表，再停机，由管理员根据可信的外部记录核对每个会话的归属，逐项写入映射。例如，只有确认原会话 `study` 属于 `alice` 时才执行下面的语句。

```sql
INSERT INTO agent_session_owner (session_id, owner_id) VALUES ('study', 'alice');
```

主键冲突时先复核已有记录，避免覆盖已有归属。无法确认的会话保留原状。正常重启后，属于有效调用者的中断任务会进入恢复流程。对旧会话进行迁移时应保持原工作区路径不变。

## 持久化任务

启动时保留原会话和问答。以下操作仅针对本人的会话。

- `POST /agent/run` 允许省略幂等键，每次省略都会创建任务。正常完成返回原有回答和用量，首次等待中遇到参数或上游错误仍返回 400 或 502。
- `POST /agent/tasks` 接收相同正文，必须提供 `Idempotency-Key`。首次受理返回 202。两种入口在同一会话内共享幂等键，重复提交已结束的任务返回 200，改变消息或技能返回 409。键限 1 至 128 个可见 ASCII 字符。
- 同步等待到期或进入 UNKNOWN 返回 202。用 `GET /agent/tasks/{taskId}` 查看状态。每次请求分配独立的 `traceId`，任务编号和会话内序号保持不变。
- `AGENT_WAIT_MS` 默认 120000 毫秒，`AGENT_SCAN_MS` 默认 1000 毫秒。等待结束不影响后台任务。
- `GET /agent/sessions/{sessionId}/tasks?after=0&limit=20` 按受理序号升序返回 `tasks`。下一页把 after 换成末项的 sequenceNo，limit 范围 1 至 100。
- `GET /agent/tasks/{taskId}/steps` 按步骤和尝试顺序返回记录。没有收到回复时 Token 数为空，`unconfirmedCost` 表示可能额外计费，`estimated` 表示已收到回复但用量由本地估算。
- `POST /agent/tasks/{taskId}/cancel` 只能取消从未开始过的 PENDING 任务。等待重试时取消会返回 409。
- `AGENT_MAX_RETRIES` 默认 3，`AGENT_RETRY_DELAY_MS` 默认 2000。首次请求后依次等待 2、4、8 秒。每次外部调用前后保存检查点，`AGENT_CHECKPOINT_BYTES` 默认 4194304 字节，超出限制停止调用。

### 核实结果不明的操作

当写文件或远端调用失去响应时，任务可能停在 `UNKNOWN`。同会话后续任务等待，重启也不会自动重放。先从步骤接口读取当前 UNKNOWN 步骤的 `operationId` 和 `attemptNo`，替换下列示例中的值。旧尝试的决定会返回 409。管理员查证后用管理密钥作为 `X-API-Key`，向 `POST /agent/tasks/{taskId}/resolve` 发送下面三种 JSON 之一。

```json
{"operationId":"实际操作编号","attemptNo":1,"decision":"CONFIRM","reason":"已在远端核对","result":"远端已写入"}
```

```json
{"operationId":"实际操作编号","attemptNo":1,"decision":"RETRY","reason":"已经核实原操作未执行","notExecuted":true,"executionStopped":true,"safeToRetry":true}
```

```json
{"operationId":"实际操作编号","attemptNo":1,"decision":"TERMINATE","reason":"不再继续本任务"}
```

补录后模型会收到原调用编号对应的结果。批准重试会沿用原操作编号。终止释放队首，已经发生的写入不会撤销。步骤记录保留处理决定、时间和原因。请求正文、工具参数、技能、记忆等保存在数据库中，应限制访问和备份权限。

## 验证

`.\mvnw.cmd test` 默认运行直接调用测试、单任务执行器子进程测试和 Spring 组装检查。如需运行真实 HTTP 和 MySQL 联调，在同一 MySQL 实例另建专用库并显式设置测试地址。测试沿用上面的用户名和密码，使用本机模拟的模型和 MCP 服务。测试会向测试库写入随机会话。

```sql
CREATE DATABASE IF NOT EXISTS mini_agent_harness_test CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

```powershell
$env:AGENT_TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3306/mini_agent_harness_test'
.\mvnw.cmd verify
```

故障测试还需要测试账户有 TRIGGER 权限，并设置 `AGENT_TEST_FAULTS=true`。升级测试另外要求一个空库，每次验证换一个空库名。测试会向库中写入原版本的建表脚本和样本，不会清空已有数据库。例如先执行下面的 SQL，再设置两个变量并运行完整验证。

```sql
CREATE DATABASE mini_agent_harness_test_upgrade_01 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

```powershell
$env:AGENT_TEST_FAULTS = 'true'
$env:AGENT_TEST_UPGRADE_URL = 'jdbc:mysql://127.0.0.1:3306/mini_agent_harness_test_upgrade_01'
.\mvnw.cmd verify
```

未提供测试地址时，MySQL 联调用例会跳过。[测试入口](src/test/java/com/xq/miniagent/AgentHttpTest.java)只接受名称以 `mini_agent_harness_test` 开头且不带连接参数的专用测试库。
