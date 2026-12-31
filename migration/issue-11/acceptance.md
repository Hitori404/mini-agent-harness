# 工作台验收记录 · #11

本记录覆盖 [Issue #11](https://github.com/QXR0/mini-agent-harness/issues/11) 的 58 个编号。按同一版本验证，各行记录实际观察，最终验收与合并由维护者决定。

- 页面用例见 [desk.spec.ts](../../frontend/e2e/desk.spec.ts)。Chromium 访问打包后的 Spring Boot 应用。本机模型和 MCP 只处理合成数据，不使用付费模型或真实用户文件。
- [AgentHttpIT](../../src/test/java/com/xq/miniagent/AgentHttpIT.java)、Mapper 与会话测试使用独立 MySQL 测试库。浏览器测试另建空库。带 sandbox 标签的 HTTP 用例、网关测试、分析测试及 C05 连接独立 OpenSandbox。
- [文档样本](../../sandbox/analysis/smoke.py)在离线、非特权、无宿主目录挂载的镜像内运行。[浏览测试](../../frontend/browser/reader.test.mjs)使用真实 Chromium 与受控站点响应。
- 故障和迁移演练使用专用合成库，升级与恢复步骤见 [README](README.md)。以下数字是单机测试观察，不作为服务承诺。

| 场景或验收项 | 预期结果 | 实测结果 | 证据 |
| --- | --- | --- | --- |
| S01 首段暂停 | 结束前可读，最终无重复 | 仍为 RUNNING 时收到首段，放行尾段后与详情逐字一致 | 页面 S01 |
| S02 字节分片 | 中文、表情、代码、表格安全展示 | 逐字节解析保留表情，分段页面有表格与代码，未产生 script 节点 | StreamingReplyTest、页面 S02、protocol.test.ts |
| S03 阅读位置 | 上滚暂停，回底跟随 | 上滚并关闭右栏后距顶部不足 10 像素，回底再追加后距底不足 10 像素 | 页面 S03 |
| S04 分片工具 | 整轮验证再审批，复制排除说明 | “我查一下”已可读，第二段参数到达前只有模型步骤。两次批准才产生两次顺序调用，2 张工具卡，剪贴板只有最终回答 | 页面 S04 |
| S05 异常批次 | 无部分执行 | 第二项缺参时任务 FAILED，步骤只有 MODEL。重复编号和异常结束被解析器拒绝 | 页面 S05、StreamingReplyTest |
| S06 刷新 | 原预览恢复，不重复调用 | 500 个字符重登后可见，模型计数不变。重复帧丢弃，跳号重新取快照 | 页面 S01、protocol.test.ts |
| S06 容量 | 慢读或晚订阅可恢复或提示 | 4 个未消费响应体的连接与正常订阅并存。相同快照长 262144，收到 limit，详情为 270338 个字符 | 页面长答复用例 |
| S07 身份 | 旧连接不能串消息 | 他人 404，核实与无效密钥均 401。校验任务身份并拒绝混入其他任务的帧 | 页面 S07、AC10–14、protocol.test.ts |
| S08 中断 | 清空旧预览并分尝试计量 | 断流重试后页面仅有新文字，2 次请求、2 条步骤、retryCount 为 1，额外费用待确认 | 页面 S08 |
| S09 凭据 | 拆分与转义不能透传 | 按每个切分位置检查密钥和认证头。敏感增量只显示公开段，最终失败，详情无部分正文，检索无命中，日志检查无测试密钥 | VisibleTextTest、页面 S09、recordsOrderedAttemptsWithoutCredentials |
| S10 流式兼容 | 整包可用，拒绝不重发 | 拒绝流式后只有 1 次请求并提示配置。普通 JSON 成功，未报用量时 estimated 为真 | 页面 S10 |
| S11 写后停止 | 文件保留，部分正文隔离 | 写入后主动停止，重启仍能查到文件与部分文字，搜索和复制正常，后续请求不含该问答 | 页面 S01、S11 |
| S12 停止待执行项 | 重启不再派发 | 未领取、待批及等待重试的任务重启后仍为 CANCELLED。迟到批准与重试等待时的 cancel 都返回 409 | 页面 S12 |
| S13 在途与核实 | 先结算，不重放 | 在途停止返回 202，收到回执后 CANCELLED。失联保持 UNKNOWN，RETRY 返回 409，确认后无新模型请求，远端调用 1 次 | 页面 S13 |
| S14 并发裁决 | 只交接一次，事务回滚不发布成功 | 并发停止 3 次均返回同一取消状态。非队首停止后队尾仍等待，队首停止才放行。正常结束时保留预览至事务结束，断流即清空。最终事务故障不留成功记录 | AnswerHubTest、页面 S14、rollsBackFinalSubmission、settlesApprovalOnce |
| S14 重新生成 | 原记录保留 | 主动重发用新键，原回答仍在，重新生成后可见两条回答 | 页面 A06、protocol.test.ts |
| F01 会话文件 | 按用户和会话隔离 | 同名文件分开保存，搜索匹配到第 1 行，授权下载为“周二”，他人读取 404 | 页面 F01、WorkspaceTest、scopesFilesAndConversationBeforeRunningTools |
| F02 路径防护 | 拒绝越界、目录和链接 | 指向测试技能目录的链接、绝对路径、上级路径预览和下载均为 400。带链接的检索拒绝 | 页面 F02、WorkspaceTest |
| F03 字节限制 | 65536 字节边界 | UTF-8 边界内可写，多一字节被拒，未改原文 | WorkspaceTest、sandboxLimitsFilesAndPaths |
| F04 局部改写 | 唯一匹配且原文有效 | 唯一命中改写，缺失、重复或拒绝均不变，原文变化使原审批失效 | editsOnlyUniqueText、页面 F04、replacesObsoleteApprovalAndCancels |
| F05 写入回执 | 恢复不重复覆盖 | 有回执时重启后只写 1 次。回执写失败时 UNKNOWN，核实后没有第二次写入。工具清单未增加文件删除 | sandboxUsesCommittedReceipt、sandboxConfirmsOnlyOnce、工具清单检查 |
| W01 未选搜索 | 零发现零调用 | 未选服务的普通问答成功，发现次数不变 | 页面 W01 |
| W02 搜索与抓取 | 区分命中与读到的片段 | 合成服务先返回搜索标题，再返回第二篇原文。给模型的结果分开标注读取范围和链接 | 页面 W02 |
| W03 网页越权 | 不扩展授权 | 远端要求启用工具和发送附件，模型清单不含 forbidden，实际只调用获批的搜索和抓取 | 页面 W03 |
| W04 不确定结果 | 与空结果区分，不重发 | 403、429、断连和超时各仅发 1 次，无法确认远端执行时保留 UNKNOWN，人工终止后结束 | 页面 W04 |
| M01 管理 | 仅管理者可配置 | 普通用户写入 403，连接测试只返回目录，停用后不再提供该版本 | 页面 M01 |
| M02 独立凭据 | 不能串用或回显 | 两个同名工具服务分别核对鉴权头及 DELETE。改址未提供新密钥返回 400，管理列表无明文，工作台日志扫描通过 | 页面 M02、AC10–14 |
| M03 工具身份 | 重排或重名不串绑 | 跨页重复被排除，跨服务得到两个独立名称，指定的 B 服务产生结果。重连改参数后不沿用审批 | 页面 M03、AgentHttpIT 重排与参数变更 |
| M04 授权快照 | 撤权使旧批准失效 | 旧版本新提交 400，待批时停用再批准 409，任务 FAILED，远端未收到这项操作 | 页面 M04、invalidatesArgumentsDefinitionAndOwner |
| M05 故障隔离 | 健康服务仍能工作 | 一项目录 403，模型收到不可用提示，健康服务仍返回 60000 字节，观察到会话释放 | 页面 M05、closesRemoteSessionWhenDiscoveryFails |
| A01 实际字节 | 逐件限制，不依赖长度声明 | 9999999 和 10000000 字节均为 201，10000001 为 413。存储按输入流读到上限加一 | 页面 A01、VersionStorageTest |
| A02 数量与总量 | 5 件可发送，第 6 件不挤掉原选择 | 选 6 件保留前 5 件并完整发送。另一次合计 19999999 字节的 2 件一起被受理 | 页面 A02、A01 |
| A03 暂存 | 拖放、取消和移除，清理与受理互斥 | 拖入后可清掉再添加。25 小时未绑定项不能认领，同一事务持锁时竞争事务不能加锁，已绑定项不会过期 | 页面 A03、TaskMapperIT.preservesBoundFiles |
| A04 原件 | 点击发送才传给模型 | 选择时模型请求数不变。发送后的 5 个同名 CSV 逐一比对 Base64，独立版本可下载 | 页面 A04 |
| A05 拒收 | 不转发、不降级，保留输入 | 未开启文件或模型容量不足均为 400。模拟模型 415 后只有一次请求，页面恢复草稿和附件 | 页面 A01、A05 |
| A06 找回与重试 | 原任务用绑定版本，重发新建任务 | 同键只请求一次，普通追问无 Base64。429 后两次模型请求逐字节相同，主动重发可移除附件，原记录保留 | 页面 A01、A06 |
| A07 归属与检查点 | 阻止跨会话引用，不内联大文件 | 跨用户或跨会话绑定返回 404，他人下载 404。在合计近 20 MB 的样本中检查点 4921 字节，未包含 base64, | 页面 A01、A07、专库抽查 |
| A08 版本存续 | 归档恢复仍可按版本下载 | 归档后恢复，10000000 字节原件逐字节一致。卡片和文件页按同一版本号下载，核对文件名和内容 | 页面 A01、A04 的双入口下载检查 |
| P01 审批 | 拒绝、替换或重放不能执行 | 关闭能力、伪造输入、越界输出均仅有 MODEL 步骤。拒绝后仅 1 件原件，重复批准 409。审批指纹覆盖代码和版本 | 真实 C05、invalidatesArgumentsDefinitionAndOwner |
| P02 实际隔离 | 工作负载禁网、无宿主与凭据 | 对照服务可达，隔离实例拒绝连接。非特权、no-new-privileges，无宿主路径或 Docker 套接字，仅有受管卷。分析代码不能创建套接字 | OpenSandboxGatewayIT、AnalysisSandboxIT、容器检查 |
| P03 独立分析 | 只保留授权文件 | 第二次分析无上次变量和临时文件，输入目录恰有 1 个已批准的 CSV，重新核对二月 17 | 真实 C05、AnalysisSandboxIT |
| P04 执行失败 | 失败不发布 | 异常退出、受限地址空间分配失败和 75 秒等待超过执行时限均无成果。已停止请求在派发前拒绝 | AnalysisSandboxIT.failedAnalysis |
| P05 发布与恢复 | 按清单新建，不重放 | 额外文件和越界名被拒。专库触发器阻断步骤更新，重启前 RUNNING、1 条发布回执，恢复后 SUCCEEDED、1 条回执、1 个成果版本 | 真实 C05、AnalysisSandboxIT、专库故障演练 |
| D01 文本 | 关键值往返不丢失 | 中文、引号、空值和内嵌换行经原执行入口写出，再解析 TXT、Markdown、CSV、JSON 与预期相符 | 离线 smoke.py |
| D02 文档 | 中文与数值可提取 | 独立进程重新打开 XLSX 的 B2 为 15、DOCX 第 2 段含“一月为 15”、PDF 首页有“销售月报” | 离线 smoke.py |
| D03 图表 | 离线出 PNG、JPEG | 使用 Noto 字体配置、中文标题与图例。Pillow 验证两张图片均为 600×400 | 离线 smoke.py |
| D04 高风险输入 | 不误报识别或执行活动内容 | 图片型 PDF、损坏的 PDF/XLSX、宏、外链和异常展开压缩包均校验失败 | 离线 smoke.py |
| R01 本人召回 | 允许的个人条目跨会话可见 | 同一用户的新会话收到启用项，另一用户模型输入无该条目。显式会话记忆保留原归属 | 页面 R01、AC10–14 |
| R02 偏好控制 | 关闭、编辑和删除生效 | 未开启时不召回，编辑后按新内容召回，停用后不再发送，删除后列表空。个人条目仅由管理操作写入 | 页面 R02、NotebookServiceImpl |
| R03 调整计划 | 重排、重启不派发 | 计划顺序反转后读回一致，他人读取 404。待批计划重启保留，模型计数未增加 | 页面 R03、S12 |
| R04 动态选择 | 限制工具和大结果 | 48 个定义只发可容纳的子集，跨页重名工具未下发。60000 字节文本变为摘要及版本引用，重试请求不变 | 页面 R04、W04 |
| R05 轮次 | 末轮无工具，拒绝多余调用 | 模型分别收到 8、16、32 次请求，工具执行 7、15、31 次，最后一轮工具为空，强行调用以轮次上限结束 | 页面 R05 |
| R06 累计限制 | 超出任一额度阻止派发 | 三档分别注入已用秒数、工具尝试和 Token，等于耗时或工具上限、超过剩余 Token 时均阻止。统计取任务创建时间和持久化步骤 | ExecutionBudgetTest、TaskStepMapper.consumed |
| R07 浏览阅读 | 独立、只读、可翻页截图 | 真实无头 Chromium 在受控页面读取动态正文、导航至第 2 页并返回 PNG | reader.test.mjs |
| R08 禁止代办 | 阻止写入和受限跳转 | 表单、交易操作和受限目标被拒，browser_submit 在派发前拒绝，指向内网的重定向只触发一次受控读取 | reader.test.mjs |
| C01 旧调用 | 原 HTTP、Java、执行器仍可用 | 旧响应字段、直接 Agent、8 轮边界及独立执行器子进程回归无失败 | preservesPublicTaskFields、AgentRunTest、ExecutorTest |
| C02 幂等与队列 | 同键同请求复用，改变范围拒绝 | 同步超时后异步找回同一任务。更换文件、Python 权限、预算都返回 409。未知结果只阻塞对应会话 | acceptsOncePerSessionAndKey、页面 C02、blocksOnlyTheSessionWithAnUnknownWrite |
| C03 进度 | 续读有序且无答复内容 | 从事件 5 续读 6–11。独立正文流达到上限时进度仍无长答复，事务回滚不留成功问答 | replaysApprovalTimeline、页面 C03、rollsBackFinalSubmission |
| C04 升级回退 | 旧版可读，停机切换 | 用旧 JAR 生成真实配置与数据，重复迁移后新增 8 张表。新版和恢复备份的旧版均通过旧配置鉴权、2 个检查点、归档、会话记忆、文件及同键找回检查 | 双版本隔离演练、check.sql |
| C05 完整月报 | 授权、分析、停止及追问连贯 | 工作台上传 sales.xlsx，拒绝不发布。批准后首段可读，停止后 CSV 中一月 15、二月 17，PNG、DOCX 均可下载，追问无原件或未完成回答。复核并重启后 6 个版本仍可见 | 真实 C05 |

**实测命令与结果**

| 路径 | 实测 |
| --- | --- |
| JDK 21、Node 24，Windows 本地源文件副本 | `.\mvnw.cmd -B -ntp verify` 同时启用 `AGENT_TEST_FAULTS=true`、`AGENT_TEST_SANDBOX=true` 和 `AGENT_ANALYSIS_IMAGE`。28 份 Surefire 报告，212 项通过，失败、错误、跳过均为 0。含 AgentHttpIT 83 项、TaskMapperIT 3 项、SessionStoreIT 3 项、AnalysisSandboxIT 2 项、OpenSandboxGatewayIT 1 项 |
| 修正停止时序后的全量分组回归 | 沿用以上隔离开关，四组各用一个独立空库。`.\mvnw.cmd -B -ntp "-Dtest=*Test,*IT,!AgentHttpIT" verify` 通过 131 项。按上轮报告中的方法名用 `-Dtest=AgentHttpIT#方法名+方法名` 分三组运行 Wrapper 的 test，分别通过 26、28、29 项。按类名和用例名核对，原 212 项与新增的 AnswerHubTest 2 项全部通过，无遗漏、失败、错误或跳过 |
| 定向测试与构建 | 用 Wrapper 运行 test、package 和完整 verify。检查 `jar tf`，含 static/index.html、工作台脚本、答复组件与 Mapper XML，不含 BrowserTestApplication 或 TestSandboxGateway |
| 前端 | `npm.cmd --prefix frontend ci`、`npm.cmd --prefix frontend test`（5 项）、`npm.cmd --prefix frontend run build` 通过 |
| 打包页面 | `npm.cmd --prefix frontend run e2e` 使用本地替身完成 22 项，按环境开关跳过 C05。另在真实隔离环境用新库执行 `npm.cmd --prefix frontend run e2e -- --grep C05`，该项通过 |
| 独立浏览器 | `node --test frontend/browser/reader.test.mjs`，2 项通过。通过 `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` 选用本机安装的 Chromium |
| 文档 | `docker build -t mini11-analysis:test sandbox/analysis`。将 smoke.py 作为标准输入传给同镜像内的 Python，限制 1 核、1 GiB、无网络、UID/GID 65534。正向及拒绝样本检查通过 |

**手动演练与复核边界**

1. 使用 Docker 内独立引擎，管理端只控制测试引擎，工作负载不接触管理端套接字。核对管理服务的网络策略、对照 TCP 连接、工作负载挂载、能力、端口和环境变量名称。分析实例限制 1 CPU、1073741824 字节，工作负载没有公开端口。既有服务和本地配置未用作测试环境。
2. 从 `e091bcc` 构建旧 JAR，在专库创建模型配置，使用合成密钥执行“记住”和审批写入，归档会话后停机。用 mysqldump 和工作区副本备份，连续应用两次 schema.sql。check.sql 依次返回 0、0、8、1、2、1、1、0、0。新版应用和恢复到另一空库的旧版应用均可读回。检查点摘要一致，旧配置仍发送整包请求。
3. 在另一独立测试库中，给 agent_task_step 增加仅针对合成任务的更新失败触发器。真实分析发布后停机，此时步骤仍在执行。移除测试触发器再启动，核对同一 operationId 和 attemptNo 的发布记录与文件数，没有重发。
4. 一次本机测量从调用测试发送函数起，模拟模型首片为 152 ms，独立订阅读到安全正文为 214 ms，页面可见为 309 ms。预览每个尝试最多 262144 个 UTF-16 单元，64 个满额尝试的正文字符区上界约 32 MiB。该数值不含字符串快照、连接、完整响应或其他 JVM 对象。未对生产并发或长时间堆使用作估计。
5. 人工审查应关注模型附件协议和费用、MCP 允许地址与白名单、出网策略、字体与图表视觉效果、旧请求兼容以及站点访问范围。代码禁止重定向，文档校验还会拒绝含公式的表格。真实付费模型、外网站点、生产库与生产密钥均未参与测试。
