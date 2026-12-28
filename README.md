# mini-agent-harness

Java 21 单 Agent 执行框架。根工程打包一个 Spring Boot 应用，提供 HTTP 入口、Chat Completions 客户端、MySQL 存储、文件工具与可选的 MCP 服务。

## 构建与直接调用

```powershell
.\mvnw.cmd package
```

项目按功能分包。直接调用时，实现 `ChatModel`、`SessionStore` 和 `RunResourceProvider`，再创建 [ReActAgent](src/main/java/com/xq/miniagent/agent/ReActAgent.java)。[AgentRunTest](src/test/java/com/xq/miniagent/agent/AgentRunTest.java) 演示了如何使用内存会话、自定义模型和工具。

```java
import com.xq.miniagent.agent.Agent;
import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.AgentResult;
import com.xq.miniagent.agent.ReActAgent;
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

自定义工具通过 `Tool.Definition()` 提供名称、用途和参数结构，通过 `Execute(argumentsJson)` 返回文本。可向模型反馈的参数或操作错误请抛出 `ToolFailure`。其他执行异常按工具重试安全性处理。

应用分页发现的 MCP 工具和执行器收到的清单共用[工具登记规则](src/main/java/com/xq/miniagent/tool/McpResources.java)。同一端点的原名必须唯一，跨页重复也会在请求模型前被拒绝。不同原名转换为相同模型名称时，保留各自的原名并为别名追加序号。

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
- [ExecutorTask](src/main/java/com/xq/miniagent/executor/ExecutorTask.java) 可用调用方持有的 `CheckpointStore` 继续同一任务。若临时故障可能已计费，执行器会在同一次尝试上补存 `unconfirmedCost`，调用方的存储应支持覆盖最新现场。命令行模式的检查点仅保存在本次进程内。独立验证见 [ExecutorTest](src/test/java/com/xq/miniagent/ExecutorTest.java)。

## 启动示例

准备 MySQL 8.0.19 或更新版本。首次使用先创建空数据库。应用和集成测试共用一份[建表脚本](src/main/resources/schema.sql)，启动时只创建缺失的表，不自动升级已有表结构。连接账户需有建表、外键、查询、插入和更新权限。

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
- 服务默认只监听本机。`sessionId` 区分大小写，同一标识可继续对话。

## 会话归属

同一数据库只运行一个应用进程。通过 `AGENT_CALLERS` 配置一个或多个调用者，格式为 `编号=密钥`，用英文逗号分隔。编号为 1 至 64 个字母、数字、下划线或连字符，区分大小写。每人使用不同的高强度随机密钥，只使用可见 ASCII 字符并避开逗号。更换密钥时保持编号不变，不能把原编号再分配给另一人。管理密钥只用于人工核实。

客户端使用 `X-API-Key` 传入个人密钥。旧的 `AGENT_API_KEY` 不提供访问权限，不能作为个人或管理密钥。没有配置个人密钥时，普通接口返回 401，队列不会派发。

新会话在首次受理成功时绑定调用者。查询、提交和取消别人的任务返回 404，查询别人的历史返回空列表。管理员的核实接口沿用独立凭据。该约束适用于 HTTP 服务，只有受信任的应用代码才能直接使用 Java 接口和工作区。

已有问答、任务、队列或会话文件的会话不能由请求自动认领。归属未分配或调用者已停用时，任务暂停调度。管理员核实归属后才能在 `agent_session_owner` 中登记调用者。

## 持久化任务

启动时保留原会话和问答。HTTP 入口沿用扁平 JSON 和原有状态码。以下操作仅针对本人的会话。

- `POST /agent/run` 允许省略幂等键，每次省略都会创建任务。正常完成返回原有回答和用量，首次等待中遇到参数或上游错误仍返回 400 或 502。
- `POST /agent/tasks` 接收相同正文，必须提供 `Idempotency-Key`。首次受理返回 202。两种入口在同一会话内共享幂等键，重复提交已结束的任务返回 200，改变消息或技能返回 409。键限 1 至 128 个可见 ASCII 字符。
- 同步等待到期或进入 UNKNOWN 返回 202。用 `GET /agent/tasks/{taskId}` 查看状态。每次请求分配独立的 `traceId`，任务编号和会话内序号保持不变。
- `AGENT_WAIT_MS` 默认 120000 毫秒，`AGENT_SCAN_MS` 默认 1000 毫秒。等待结束不影响后台任务。
- `GET /agent/sessions/{sessionId}/tasks?after=0&limit=20` 按受理序号升序返回 `tasks`。下一页把 after 换成末项的 sequenceNo，limit 范围 1 至 100。
- `GET /agent/tasks/{taskId}/steps` 按步骤和尝试顺序返回记录。没有收到回复时 Token 数为空，`unconfirmedCost` 表示可能额外计费，`estimated` 表示已收到回复但用量由本地估算。
- 如果模型回复因检查点超限或包含凭据而被拒收，任务失败，正文不会写入检查点、步骤结果或问答。步骤和任务结果仍保留已知或估算的用量，以及此前未确认的费用标记。
- `POST /agent/tasks/{taskId}/cancel` 只能取消从未开始过的 PENDING 任务。取消队首与放行下一项在同一事务中完成。等待重试时取消会返回 409。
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

## 代码结构

- [任务入口](src/main/java/com/xq/miniagent/task/controller/TaskController.java)负责绑定请求和选择响应状态。[任务服务](src/main/java/com/xq/miniagent/task/service)按受理、执行、检查点、重试、恢复和人工核实划分事务边界。耗时的模型、工具调用和同步等待都在事务外进行。
- [任务转换器](src/main/java/com/xq/miniagent/task/convert)和[会话转换器](src/main/java/com/xq/miniagent/session/convert)使用 MapStruct。Maven 编译时运行 Lombok 和 MapStruct 注解处理器，生成的实现位于 `target/generated-sources/annotations`。
- 持久化使用 MyBatis-Plus。[Mapper XML](src/main/resources/mapper)集中定义队列锁、条件更新和聚合查询。事务内每次锁定读取都访问数据库。变更映射后应运行专用 MySQL 验证。

直接调用仍可使用 `Agent.Run`、`ReActAgent.Resume`、`Tool.Execute` 和 `mcp.McpClient`。原先直接依赖应用内部类的 Java 调用方需要同步调整导入和注入方式。

| 原依赖 | 现在使用 |
| --- | --- |
| `session.JdbcSessionStore` | 注入 `session.SessionStore`，原 Bean 名 `jdbcSessionStore` 仍可用 |
| `task.TaskRepository` | 受理、查询和取消使用 `task.service.TaskService`，后台领取和完成使用 `task.service.TaskExecutionService` |
| `CallerCredentials` | `auth.CallerCredentials`，方法名改为小驼峰 |
| `AgentConfiguration.CreateAgent` | `config.AgentConfiguration.createAgent`，原 Bean 名 `CreateAgent` 仍可用 |

## 验证

`.\mvnw.cmd test` 默认运行直接调用、执行器子进程、工具、HTTP 控制器和 Spring 组装等测试。Surefire 在 `test` 阶段同时发现 `*Test` 和 `*IT`，因此 `package` 和 `verify` 也会执行这些检查。报告位于 `target/surefire-reports`。

真实 HTTP 和 MySQL 联调需要单独的测试库。测试沿用上面的用户名和密码，使用本机模拟的模型和 MCP 服务，会向测试库写入随机会话。

```sql
CREATE DATABASE IF NOT EXISTS mini_agent_harness_test CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

```powershell
$env:AGENT_TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3306/mini_agent_harness_test'
.\mvnw.cmd verify
```

故障测试还需要测试账户有 TRIGGER 权限。沿用同一个专用测试库，设置以下变量后运行完整验证。

```powershell
$env:AGENT_TEST_FAULTS = 'true'
.\mvnw.cmd verify
```

测试地址仅接受库名以 `mini_agent_harness_test` 开头且不带连接参数的专用 MySQL 地址。未提供符合条件的地址时，以下集成测试会跳过。

- [AgentHttpIT](src/test/java/com/xq/miniagent/AgentHttpIT.java)验证鉴权、排队、取消、重启恢复、故障回滚和人工核实。
- [TaskMapperIT](src/test/java/com/xq/miniagent/task/mapper/TaskMapperIT.java)验证锁竞争和时间精度。
- [SessionStoreIT](src/test/java/com/xq/miniagent/session/SessionStoreIT.java)验证会话游标、问答和事务回滚。
