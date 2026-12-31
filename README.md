# mini-agent-harness

Java 21 单 Agent 执行框架。根工程打包一个 Spring Boot 应用，提供 HTTP 入口、Chat Completions 客户端、MySQL 存储、文件工具与可选的 MCP 服务。

## 构建与直接调用

打包使用 JDK 21、Node.js 24 和 npm。Maven 在 `prepare-package` 按 `frontend/package-lock.json` 安装依赖，
运行前端测试、TypeScript 检查和 Vite 构建，将静态资源放入应用 JAR。单独运行 Java 测试无需 Node.js。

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

准备 MySQL 8.0.19 或更新版本。首次使用先创建空数据库。应用和集成测试共用一份[建表脚本](src/main/resources/schema.sql)，启动时只创建缺失的表，不自动升级已有表结构。连接账户需有建表、外键、查询、插入和更新权限，以及对 `agent_session_sandbox`、`agent_preference` 和 `agent_file_version` 的删除权限。

HTTP 服务还需要[配置 OpenSandbox](#会话沙箱)。即使只对话，队首任务也会先核实隔离。缺少配置或隔离检查不通过时，任务在请求模型前失败。直接 Java 调用和独立的 `--executor` 无需配置沙箱。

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
$env:AGENT_SANDBOX_URL = Read-Host '受信管理服务根地址'
$env:AGENT_SANDBOX_KEY = [System.Net.NetworkCredential]::new('', (Read-Host '独立的沙箱管理密钥' -AsSecureString)).Password
$env:AGENT_SANDBOX_IMAGE = Read-Host '核准的 Python 镜像'
$env:AGENT_SANDBOX_PROBE = Read-Host '隔离对照目标 IPv4:端口'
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

- `AGENT_MCP_URL` 保留给旧调用。工作台把它列为「启动 MCP」，只有在本条消息选中时才发现和调用。
- `AGENT_WORKSPACE` 默认是 `./.mini-agent/workspace`。可选的 `skill` 请求字段指定共享的 `skills/<skill>/SKILL.md`。会话文件分目录存放。
- `AGENT_CONTEXT_TOKENS` 默认 8192。按每百万 Token 设置 `AGENT_INPUT_PRICE` 和 `AGENT_OUTPUT_PRICE`，缺少任一单价时费用返回 `null`。
- 服务默认只监听本机。`sessionId` 区分大小写，同一标识可继续对话。

## 个人 Agent 工作台

启动上面的应用后用桌面浏览器打开 `http://127.0.0.1:8080/`，无需另启前端服务。
[离线演示页](demo/agent-run-demo.html) 仍可独立打开。工作台直接展示三栏界面，没有登录页、账号注册或登录会话。
在工具栏「个人密钥」中临时填写个人 API Key。刷新页面、凭据失效或在「设置」清除密钥后需重新填写。
浏览器只使用同源请求，不在 URL、Cookie 或浏览器持久存储中保存密钥。远程访问应由受信任的 HTTPS 入口提供。

- 新会话在首条消息受理后出现。输入 `/` 或使用「技能」选择本条消息的技能。
  「记住：周二复习」在任务成功后更新会话记忆。搜索支持标题、提问与回答，最多显示最近 100 个命中。
- 选择消息查看执行详情。重新打开会话可继续查看待批任务或核实结果。断线按事件编号续接。
  「同键重提」只找回当前页面中响应丢失的提交。「重新发送」新建任务，有写入或远端调用时需要确认。
- 审批使用个人凭据。核实结果只在提交时使用独立管理密钥，失败或冲突后重新核对当前尝试。
  关闭页面不取消任务。已归档的会话保留内容，恢复后才能发送新消息。

### 生成、停止与文件

新建模型配置默认流式答复。按服务能力勾选工具、图片或文件支持。旧配置与启动模型保持整包答复。
如果服务明确拒绝流式，请先核对配置。一次请求返回普通 JSON 时直接展示，不自动切换协议再发一次。

- 用个人 `X-API-Key` 订阅 `GET /agent/tasks/{taskId}/stream`。按 `taskId`、`step`、`attempt` 隔离正文。每次连接的 `snapshot` 从 `seq=0` 整段替换，后续 `delta` 按序追加，重复丢弃，跳号重连。`limit` 表示本次预览到达限制，等待最终详情。内存最多同时预览 64 个尝试，每个 262,144 个 UTF-16 单元，进程重启不保留预览。
- 原 `/events` 仅用于已提交的进度，可用 `Last-Event-ID` 重连。以任务详情中已提交的 `reply` 为准。步骤卡片、审批参数、中间说明不进入复制的最终答复。
- `POST /agent/tasks/{taskId}/stop` 返回 `Result<TaskVO>`。停止处理中为 202，已有终态为 200。主动停止沿用 `CANCELLED` 和 `TASK_CANCELLED`，详情增加 `stopRequested` 和可选 `partialReply`。已写文件保留，部分答复可检索和复制，未完成问答不会带入后续上下文。结果不明仍需独立核实，停止后只允许确认或终止。
- 文件页可按行查找、预览及下载当前会话的 UTF-8 文本。单文件上限为 65,536 字节。局部编辑要求唯一命中，覆盖、改写和新建都要审阅。本地工作区应只允许服务账户访问。
- 拖入或选择原件后先暂存 24 小时。发送时核对模型和版本，每条消息最多 5 个文件，每个最多 10,000,000 字节。当前任务每次请求模型时附上所选完整原件，普通追问不再附带。附件与成果按不可变版本保存在工作区的 `.versions` 中，同名文件可分别取回。重新生成前请核对清单和外部操作。

### 按消息选择工具与预算

新工作台通过 HTTP 请求的可选 `options` 字段启用扩展功能。缺省时保留旧 8 轮、原工具和审批配置。
含 `options` 的请求始终逐次审批外部工具、写入和代码执行。只读文本与时间免审。
同一幂等键找回原任务，改变消息、技能、服务版本、附件或预算会返回 409。

```json
{
  "sessionId": "sales-example",
  "message": "列出本会话文件",
  "options": { "budget": "STANDARD", "services": [], "files": [], "python": false, "memory": false }
}
```

| 档位 | 模型轮次 | 总耗时 | 工具尝试 | 总 Token 上限 |
| --- | ---: | ---: | ---: | ---: |
| QUICK | 8 | 10 分钟 | 16 | 64,000 |
| STANDARD（默认） | 16 | 30 分钟 | 48 | 4,000,000 |
| COMPLEX | 32 | 60 分钟 | 96 | 20,000,000 |

这些是调度上限，不能扩大模型上下文。原件按 Base64 后每四个字符约一个 Token 估算。最后一轮只允许正文。
「个人记忆」按本人显式保存并按消息开启，最多召回四条已启用且关键词匹配的条目。计划供人工勾选、排序，不派发工具。

在「设置」用管理者个人凭据管理 HTTP(S) 服务。使用可信 HTTPS 地址或受控的本机端点。
指定独立的 Bearer 凭据、500–60,000 毫秒超时和原名白名单。更换地址需重新配置凭据。
连接测试只做协议初始化与目录发现。停用、改址、修改白名单都会产生新版本，旧任务不能继承新授权。

- `MCP` 支持按白名单选择的远端工具。`EXA` 仅开放 `web_search_exa`、`crawling_exa`，搜索命中与已读片段分开标注。
- `BROWSER` 使用独立的只读 Playwright 服务。安装前端依赖和 Chromium 后，用专用低权限账户设置随机 `READER_KEY`（至少 24 字符）和英文逗号分隔的 `READER_ORIGINS`（仅填允许访问的公开 HTTPS 源，末尾不加斜线）。运行 `node frontend/browser/server.mjs`，登记 `http://127.0.0.1:8127/mcp` 和对应密钥。允许 `browser_read`、`browser_link`、`browser_screenshot`。每次调用新开浏览器，只读同源 GET 与当前页实际存在的导航链接，拒绝重定向、私网地址和表单。只登记纯阅读站点，部署侧也应阻断浏览器到内网和控制面的访问。

### 离线分析

在隔离的 OpenSandbox 工作负载引擎构建并预置镜像。构建阶段需要依赖源，执行阶段禁网。
管理服务、出网对照和沙箱环境仍按[会话沙箱](#会话沙箱)设置。不要把宿主目录、Docker 套接字或任何密钥挂进工作负载。

```powershell
docker build -t mini-agent-analysis:local sandbox/analysis
$env:AGENT_ANALYSIS_IMAGE = 'mini-agent-analysis:local'
```

未设置镜像时不提供分析入口。选择支持工具与附件的模型，附上工作簿，按消息勾选「离线 Python 分析」。
先核对 `execute_python` 的代码、输入版本及输出名。代码通过 `inputs[版本号]` 读取已授权路径，在当前目录写出 `outputs` 中声明的文件。
每次新建实例，单个应用同时运行一次分析，1 核、1 GiB，代码执行限时 60 秒。最多 5 个成果，每个最多 10 MB。
仅接收 TXT、Markdown、CSV、JSON、DOCX、XLSX、文本型 PDF、PNG、JPEG。校验拒绝扫描 PDF、公式、宏、外部引用和超限展开。
图表可选 `Noto Sans CJK JP`。关闭实例、核对清单后才发布新版本，原版本保持不变。

### 管理共享模型

可选配置 `AGENT_WORKBENCH_OWNER` 为 `AGENT_CALLERS` 中唯一获准管理模型的调用者编号，
另用 `AGENT_WORKBENCH_KEY` 提供独立随机生成的 32 字节密钥的 Base64 文本。通过部署密钥管理工具注入并单独备份，
不得复用个人、管理或模型密钥。缺少任一配置时不提供管理能力。已有动态配置时必须保留原加密密钥，
否则无法解密，不能用启动密钥替代。启动配置仍来自环境变量，不可直接编辑。

在「设置」新增配置时填写完整 Chat Completions 地址、模型标识、输入容量和独立模型密钥。
仅使用受信服务，允许 HTTPS 或本机 HTTP，不接受用户信息、查询串或片段。输入容量至少 1024 Token。
编辑同一地址时密钥留空沿用原值。更换服务地址必须提供该服务独立的凭据。
选择「切换」立即对所有 HTTP 会话生效，输入、输出单价仍来自启动配置。
有任何排队、执行、等待重试、等待审批或结果待核实的任务时，模型配置只读。

新接口以 `/agent/workbench` 为前缀，沿用 `X-API-Key`，响应为 `code`、`message`、`data`，
成功业务码为 0。旧客户端继续使用原任务响应。切换服务后，每个旧会话首次续聊前都需核对目标地址。

| 请求 | 用途 |
| --- | --- |
| `GET /agent/workbench` | 个人能力、技能名称和核实开关 |
| `GET /sessions`、`GET /sessions/{id}?after=0` | 本人会话与消息，每页 50 条，按末条受理序号继续读取 |
| `POST /sessions/{id}`、`POST /search` | 按需提交 `title`、`pinned`、`archived` 或搜索正文 `{"query":"周二"}` |
| `GET /models`、`POST /models`、`POST /models/{id}`、`POST /models/{id}/activate` | 查询、新增、编辑、切换共享配置 |
| `GET /sessions/{id}/destination` | `required` 为真时展示 `url`，用户同意发送近期问答、摘要和长期记忆后，将 `confirmation` 原样填入 `POST /agent/tasks` 或 `POST /agent/run` 请求体的 `modelConfirmation` 字段。过期或缺少确认返回 409，须重新核对 |
| `GET /connectors`、`POST /connectors`、`POST /connectors/{id}`、`POST /connectors/{revision}/test` | 查询、管理、连接测试。消息的 `services` 传选中的 `revision` |
| `POST /sessions/{id}/files`、`POST /sessions/{id}/files/preview`、`POST /sessions/{id}/files/download` | 按 `query` 搜索，按相对 `path` 预览或下载 |
| `POST /attachments`、`GET /attachments/model` | 用 `application/octet-stream` 和百分号编码的 `X-File-Name` 上传。发送时填 `options.files` 版本号数组和 `options.modelRevision` |
| `GET /attachments/{session}/versions`、`GET /attachments/{session}/versions/{id}` | 查询当前会话版本或按编号下载 |
| `GET /memory`、`POST /memory`、`POST /memory/{id}`、`POST /memory/{id}/remove` | 查看、新建、编辑和删除个人记忆 |
| `GET /plans/{task}`、`POST /plans/{task}` | 读取和保存有序的任务计划 |

升级前请按[迁移与恢复步骤](migration/issue-11/README.md)停止服务并备份数据库、密钥及工作区。首版工作台启动时新增 `agent_model_state`、`agent_model_profile` 和
`agent_session_view`，不修改既有任务和会话表。旧会话初始目标按升级时的启动地址判断，请保持原服务地址。
已保存的模型密钥使用 AES-GCM 加密，绑定配置编号和地址。单实例运行，存在未完成任务时不要通过部署参数更换启动模型。
回滚前应处理未结束任务并核对启动服务的授权范围。旧版本不识别归档和续聊确认。

## 会话沙箱

### 部署与升级

1. 使用受信任的 Docker OpenSandbox 管理服务。实测版本为 1.3.1，配套 `opensandbox/execd:release-1.3.1` 和 `opensandbox/egress:release-1.3.1`。管理端、工作负载和网络边车分开运行。只有管理服务可控制 Docker。应用、工具和工作负载均不得挂载 Docker 套接字、宿主目录或凭据。管理地址使用 HTTPS，仅本机可用形如 `http://127.0.0.1:18091` 的地址。本机部署使用 bridge，`docker.host_ip`、`docker.publish_host` 和管理监听地址均设为 `127.0.0.1`，使用 direct 入口。限制管理端和数据端口的访问者。
2. 按[网络隔离说明](https://open-sandbox.ai/guides/network-security)配置 `egress.mode = "dns+nft"`、`egress.disable_ipv6 = true` 和 `docker.no_new_privileges = true`。工作负载禁用特权并移除 NET_ADMIN、NET_RAW 等能力。选择带有 `/usr/local/bin/python`、时区库和 `sleep` 的可信镜像，实测为 `python:3.14-slim-bookworm`。核验镜像来源，限制谁能更改镜像、网络策略和实例元数据。
3. 用同一网络中由部署方控制的 TCP 服务做出网对照。先从未隔离的测试容器确认能连接，再将目标的非回环 IPv4 与端口填入 `AGENT_SANDBOX_PROBE`。保持目标可用，避免把目标停机或网络丢包当成隔离证据。创建时默认拒绝全部出网。每次连接都比对创建标识、实例、镜像、策略和执行模式，再从 UID/GID 65534 的进程检查有效能力、提权限制、套接字路径及直连结果。部署方还要独立核查实际挂载和端口。
4. 升级前停止旧调度器，备份数据库和工作区。已有六张表的版本只新增 `agent_session_sandbox`，旧会话在首次领取时建立绑定，原队列、确认文件和检查点沿用。新旧调度器不能同时运行。回滚前先停调度，核实未决写入和仍存活的实例。旧版 HTTP 会在宿主执行工具，要求隔离的环境应保持停服直至恢复新版本。

### 调度与恢复

两个 HTTP 入口共用单实例调度器。排队、查询、幂等重提和领取前取消都不会创建容器。会话标识区分大小写，MySQL 对会话、创建标识和远端实例编号分别保证唯一。应用通过[官方 Java SDK](https://open-sandbox.ai/sdks/kotlin)连接、执行、续期和回收，创建使用一次管理请求以便先持久化实例编号，再等待就绪。另读取实际策略的 `enforcementMode`，仅接受无例外且执行模式为 `dns+nft` 的拒绝策略。

| 环境变量 | 默认值 | 含义 |
| --- | --- | --- |
| `AGENT_SANDBOX_IDLE` | 30m | 从队列清空开始计算的保留时间 |
| `AGENT_SANDBOX_TTL` | 60m | 创建与续期时长，至少 60 秒且整秒值须大于空闲时间加维护周期，并符合管理服务上限 |
| `AGENT_SANDBOX_INTERVAL` | 5m | 维护周期。运行、等待重试、等待审批和 UNKNOWN 都占用队首。交接前再续期，回收前锁定队列复核 |
| `AGENT_SANDBOX_TIMEOUT` | 20s | 连接就绪及各次管理、工具调用的超时，各阶段耗时会累加 |
| `AGENT_SANDBOX_RETRIES` | 2 | 准备阶段确认未执行时的额外重试次数，范围 0 至 20 |
| `AGENT_SANDBOX_DELAY` | 1s | 准备重试及待核实绑定的再次查询间隔，实际派发也受扫描周期影响 |

宿主只读加载不超过 16 KiB 的技能，保留模型和 MCP 连接。会话容器运行[固定操作程序](src/main/resources/sandbox/operation.py)。时间采用 JVM 时区并带偏移量。文件限会话目录下的 UTF-8 普通文本，最多 64 KiB。容器每次只接收获准内容，使用独立进程和临时目录，结束后清理。宿主比对返回内容，复核路径、归属、绑定和尝试，再同目录原子替换。工作区应由应用独占，避免其他进程替换路径或引入链接。后续模型失败不会撤销已保存的文件。

- 创建响应丢失时，`CREATING` 只按 `mini-agent-ticket` 查询。查不到、结果冲突或停用无法确认时，只暂停该会话，保持原任务可查。遇到长期未决记录，运维应先停止调度并按创建标识核实管理服务记录和实际容器，确认旧请求不可能再创建、旧实例均已停用后才可解除对应预留。不能仅凭查询为空或等待超时删除绑定。
- 重启后优先重连 `READY` 实例。未正常交接的 `LEASED` 实例和清理失败的 `RETIRING` 实例须确认已停用才能替换。应用停机时服务端可按有效期回收。回收不清除历史、记忆、确认文件或 UNKNOWN。
- 写入已提交回执但步骤中断时，重启按任务、操作与尝试编号补齐结果。文件替换和数据库提交无法组成一个原子事务，无法确认的写入按[人工核实流程](#核实结果不明的操作)处理。补录只提交核实结果，不重新写文件。

## 会话归属

同一数据库只运行一个应用进程。通过 `AGENT_CALLERS` 配置一个或多个调用者，格式为 `编号=密钥`，用英文逗号分隔。编号为 1 至 64 个字母、数字、下划线或连字符，区分大小写。每人使用不同的高强度随机密钥，只使用可见 ASCII 字符并避开逗号。更换密钥时保持编号不变，不能把原编号再分配给另一人。管理密钥只用于人工核实。

客户端使用 `X-API-Key` 传入个人密钥。旧的 `AGENT_API_KEY` 不提供访问权限，不能作为个人或管理密钥。没有配置个人密钥时，普通接口返回 401，队列不会派发。

新会话在首次受理成功时绑定调用者。查询、提交和取消别人的任务返回 404，查询别人的历史返回空列表。管理员的核实接口沿用独立凭据。该约束适用于 HTTP 服务，只有受信任的应用代码才能直接使用 Java 接口和工作区。

已有问答、任务、队列或会话文件的会话不能由请求自动认领。归属未分配或调用者已停用时，普通任务暂停调度，已启用审批的任务在队首复核失权后失败。管理员核实归属后才能在 `agent_session_owner` 中登记调用者。

## 持久化任务

启动时保留原会话和问答。HTTP 入口沿用扁平 JSON 和原有状态码。以下操作仅针对本人的会话。

- `POST /agent/run` 允许省略幂等键，每次省略都会创建任务。正常完成返回原有回答和用量，首次等待中遇到参数或上游错误仍返回 400 或 502。
- `POST /agent/tasks` 接收相同正文，必须提供 `Idempotency-Key`。首次受理返回 202。两种入口在同一会话内共享幂等键，重复提交已结束的任务返回 200，改变消息或技能返回 409。键限 1 至 128 个可见 ASCII 字符。
- 同步等待到期或进入 `WAITING_APPROVAL`、`UNKNOWN` 返回 202。用 `GET /agent/tasks/{taskId}` 查看状态。每次请求分配独立的 `traceId`，任务编号和会话内序号保持不变。
- `AGENT_WAIT_MS` 默认 120000 毫秒，`AGENT_SCAN_MS` 默认 1000 毫秒。等待结束不影响后台任务。
- `GET /agent/sessions/{sessionId}/tasks?after=0&limit=20` 按受理序号升序返回 `tasks`。下一页把 after 换成末项的 sequenceNo，limit 范围 1 至 100。
- `GET /agent/tasks/{taskId}/steps` 按步骤和尝试顺序返回记录。没有收到回复时 Token 数为空，`unconfirmedCost` 表示可能额外计费，`estimated` 表示已收到回复但用量由本地估算。
- 如果模型回复因检查点超限或包含凭据而被拒收，任务失败，正文不会写入检查点、步骤结果或问答。步骤和任务结果仍保留已知或估算的用量，以及此前未确认的费用标记。
- `POST /agent/tasks/{taskId}/cancel` 可取消首次领取前的 `PENDING` 任务或 `WAITING_APPROVAL` 任务。取消队首与放行下一项在同一事务中完成。等待重试时取消会返回 409。
- `AGENT_MAX_RETRIES` 默认 3，`AGENT_RETRY_DELAY_MS` 默认 2000。首次请求后依次等待 2、4、8 秒。每次外部调用前后保存检查点，`AGENT_CHECKPOINT_BYTES` 默认 4194304 字节，超出限制停止调用。

### 审批工具调用

旧请求的 `AGENT_APPROVAL_ENABLED` 默认 `false`。开启后，两个 HTTP 入口受理的新任务逐项审批 `write_file` 和所有远端 MCP 调用。内置 `read_file` 和 `current_time` 免审。任务首次入队时保存开关和 `AGENT_APPROVAL_TIMEOUT`（默认 `30m`）。每次申请从首次保存起计时，重连、重启和幂等重提都不延长截止时间。直接 Java 调用和独立执行器沿用原行为。

以下路径相对 `/agent/tasks/{taskId}`。每次请求都使用所有者的个人 `X-API-Key` 请求头。密钥不能写进 URL。

1. 任务处于 `WAITING_APPROVAL` 时，从任务详情取得 `approvalId` 与数据库本地时间 `approvalDeadline`。任务仍占队首，执行线程和外部连接已释放，`/steps` 中尚无待批尝试。
2. 用 `GET /approvals/{approvalId}` 查看 `preview`。新建文件提供 `path`、`content`，覆盖另有 `original`、`diff`。远端提供 `originalName`、`description`、脱敏的 `arguments`。只在预览仍与申请匹配时展示。用 `GET /approvals` 查看历次申请、失效原因和决定，不含正文。
3. 向 `POST /approvals/{approvalId}/decision` 提交 `{"decision":"APPROVE","reason":"已核对变更"}` 或 `{"decision":"REJECT"}`。理由可选。批准后重新领取原任务并复核，重复或迟到的决定返回 409。每个批准只适用一次尝试，管理员允许重试后也须重新申请。
4. 目标文件或参数变化时，旧申请标为 `INVALIDATED`，仍可执行的操作换新编号重新审批。原工具无法匹配、内容无法安全预览、失权或超时均使任务进入 `FAILED` 并交接队首。拒绝或主动取消进入 `CANCELLED`，此前生效的操作保留。

### 回放任务进度

即使关闭审批，所有者也可用支持自定义请求头的流式 HTTP 客户端访问 `GET /agent/tasks/{taskId}/events`。成功响应为 `text/event-stream`。每帧的 `id` 与 JSON 数据中的 `eventId` 一致，按 `(taskId, eventId)` 去重。

- 首连从最早的已保存事件开始。断开后用个人凭据和请求头 `Last-Event-ID: 5` 从事件 6 接续。格式错误、负数或超过当前最新编号时返回 400，未建立订阅。重连不会触发执行或重新审批。
- `AGENT_EVENTS_HEARTBEAT` 默认 `15s`。注释心跳没有编号，不入库。每条连接独立按页读取，输出持续不可写 5 秒后断开。通过最后处理成功的事件编号补收。
- `MODEL_COMPLETED` 的 `usage` 属于单次回复，终态的 `usage` 是汇总值。输入或输出量未知时保留空值，可能有其他费用时检查 `unconfirmedCost`。
- 收到 `TASK_SUCCEEDED`、`TASK_CANCELLED` 或 `TASK_FAILED` 后订阅结束。完整回答从任务详情取得。工具明确失败、等待审批、等待核实或安排重试期间仍可继续订阅。

升级前停止旧调度器并备份。启动脚本新建 `agent_task_policy`、`agent_task_approval` 和 `agent_task_event`，旧任务不补造历史，未启用审批的旧任务沿原策略继续。审批和事件随任务保存，需按任务量规划存储。回滚前先处理所有启用审批的未结束任务，旧版本无法识别其授权约束。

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

### 工作台与桌面浏览器

使用 Node.js 24。在仓库根目录运行以下命令可单独检查前端。打包时 Maven 也会执行这三步。

```powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend test
npm.cmd --prefix frontend run build
```

端到端测试使用已打包的 JAR 和 `target/test-classes` 中的沙箱替身。先按下文运行
`.\mvnw.cmd verify`。每次浏览器测试另建空的本机 MySQL 测试库，库名以
`mini_agent_harness_test_browser` 开头。提供测试账户的 `AGENT_DB_USERNAME`、`AGENT_DB_PASSWORD`。
首次运行安装 Chromium，或设置 `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` 指向已有的 Chromium 可执行文件。

```powershell
$env:AGENT_TEST_DB_URL = 'jdbc:mysql://127.0.0.1:3306/mini_agent_harness_test_browser01'
Push-Location frontend
npx.cmd playwright install chromium
Pop-Location
npm.cmd --prefix frontend run e2e
```

Playwright 自动启动本地应用、两套模拟模型和模拟 MCP 服务，使用临时工作区和随机测试密钥。
套件覆盖离线演示、密钥清理、进度续接、审批、核实及跨窗口模型切换。
控制台输出各场景结果，HTML 报告位于 `frontend/playwright-report/index.html`。
测试后数据库保留供检查，切勿指向业务库或与 Java 测试共用同一库。

### 后端回归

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

默认 HTTP 联调用沙箱替身。真实隔离验收使用独立的 OpenSandbox 服务和空的专用测试库，按上文配置四项沙箱连接参数，设置 `AGENT_TEST_DB_URL` 和 `AGENT_TEST_FAULTS=true`，再执行以下命令。模型和 MCP 仍由本机模拟。标记 `sandbox` 的 HTTP 用例和 `OpenSandboxGatewayIT` 使用真实实例，另配 `AGENT_ANALYSIS_IMAGE` 启用 `AnalysisSandboxIT`，创建丢包、清理失败等通过故障注入复现。停机测试会等待服务端真实回收。

```powershell
$env:AGENT_TEST_SANDBOX = 'true'
.\mvnw.cmd verify
```

浏览器测试默认运行本地模型、MCP 与会话沙箱替身。真实分析单独使用新的浏览器专库，设置 `AGENT_TEST_SANDBOX=true` 和上述沙箱、分析镜像变量。用 `sandbox/analysis/sales.py` 在离线分析镜像中生成合成样本，将标准输出的 Base64 文本赋给 `AGENT_TEST_SALES`，运行 `npm.cmd --prefix frontend run e2e -- --grep C05`。独立浏览器策略测试用 `node --test frontend/browser/reader.test.mjs`。详见[逐项验证记录](migration/issue-11/acceptance.md)。

测试期间用 `docker ps --filter label=mini-agent-ticket` 定位本次工作负载。选择性检查 `Mounts`、`HostConfig.Privileged`、`CapDrop`、`SecurityOpt` 和边车端口。核对环境名单、日志、`agent_task_step` 和 `agent_task.checkpoint_json` 不含测试密钥，避免输出原文。测试结束核实本次创建的实例均已停用。

测试地址仅接受库名以 `mini_agent_harness_test` 开头且不带连接参数的专用 MySQL 地址。未提供符合条件的地址时，以下集成测试会跳过。

- [AgentHttpIT](src/test/java/com/xq/miniagent/AgentHttpIT.java)验证鉴权、排队、取消、逐次审批、事件回放、重启恢复、故障回滚和人工核实。
- [TaskMapperIT](src/test/java/com/xq/miniagent/task/mapper/TaskMapperIT.java)验证锁竞争和时间精度。
- [SessionStoreIT](src/test/java/com/xq/miniagent/session/SessionStoreIT.java)验证会话游标、问答和事务回滚。
