# CubeSandbox 接入验证

## S01 环境检查，2026-12-26

没有可供此次测试的 CubeSandbox 实例、服务地址或 Java 模板，版本未知。未安装服务、修改虚拟化配置或分配云资源。

| 观察位置 | 实测 |
| --- | --- |
| Windows 11 专业版 10.0.26300 | 16 核 32 线程，约 31.2 GiB 内存，系统盘 NTFS 剩余约 79 GiB，已启用虚拟化，宿主 Java 21.0.9 |
| WSL 2 Ubuntu 24.04.2 | Linux 5.15.167.4，x86_64，32 个逻辑处理器，15593 MiB 内存。根挂载为 ext4，未发现已挂载的 XFS。虚拟磁盘报告的 935 GiB 可用容量不代表宿主可用空间。 |
| WSL 当前用户 | 存在 /dev/kvm，读写检查均未通过。未找到 qemu-system-x86_64、cube 或 cubectl。Docker Desktop 服务未启动。 |

在 PowerShell 运行 `wsl.exe --list --verbose`，进入 Ubuntu 后执行下列只读检查即可复核。

```sh
uname -srmo
nproc
free -m
df -hT / /var/lib
findmnt -t xfs
ls -l /dev/kvm
test -r /dev/kvm && echo kvm-readable
test -w /dev/kvm && echo kvm-writable
command -v qemu-system-x86_64 cube cubectl
```

本机未满足已部署测试环境这一条件。后续接入需准备[开发环境](https://docs.cubesandbox.com/guide/dev-environment)或独立测试服务、Java 21 模板及限定范围的创建、观测和销毁权限。实验应分别记录首次和重复创建的实例编号、资源配置、创建到就绪、得到已知结果及销毁耗时。需在正常退出、失败和启动超时后核对回收，在下一实例核对旧标记和进程不可见。

真实沙箱样本数为 0。未测得沙箱内 Java 就绪、隔离效果、回收能力、资源用量和运行成本。S04 至 S10 的依赖尚未满足。本机独立进程和模拟服务的结果不能用于判定沙箱验收通过。

## S02 和 S03 本机验收，2026-12-26

Windows 11、Java 21.0.9、Maven Wrapper 3.10.3，使用仅监听回环地址的临时 MySQL 9.3.0 实例，模型和 MCP 皆为本机模拟服务。按照 [README](../../README.md#验证) 设置专用测试库、独立升级空库及触发器开关。审查前 63 项通过，[审查](review.md)后增加凭据回归，再次使用新建的两个空库运行 `.\mvnw.cmd -o -B -ntp verify`。

| 套件 | 通过 | 失败或错误 | 跳过 |
| --- | ---: | ---: | ---: |
| AgentRunTest | 13 | 0 | 0 |
| ExecutorTest | 3 | 0 | 0 |
| MiniAgentHarnessApplicationTests | 1 | 0 | 0 |
| AgentHttpTest | 47 | 0 | 0 |
| 合计 | 64 | 0 | 0 |

- 独立 JVM 在无数据库环境下只执行一项请求。验证技能和历史、工具调用编号、用量累计、待提交记忆、失败位置、MCP 会话释放与拒绝宿主文件工具。仅交付一个 MCP 定义，服务不允许列出目录，仍能按原名调用。内存检查点测试在三项工具中的第二项完成后恢复，复用前两项。
- 两个调用者争用同一会话，仅一项受理，另一项返回 404。跨入口重提、查询、步骤、历史、撤销和人工处理均验证权限。实际执行器连接模拟服务，不同会话同名文件与记忆重启后互不混用。
- 已有问答、未归属队列或仅存目录的旧会话不能被认领。升级旧库时拒绝未分配会话，管理员设置归属后原问答和记忆仍可用。启动调度不会把无归属任务交给模型。故障注入、重试与人工核实原有测试继续通过。
- 检查主测试库，缺失归属、队首错位、成功问答关联异常和仍在执行的尝试均为 0。

另在同一份最终 JAR 上运行两种模式，不计入 64 项。执行 `java -jar target/mini-agent-harness-0.0.1-SNAPSHOT.jar --executor`，按 README 传入只允许时间工具的任务，脚本模型第一次要求查询时间、第二次回答，核对 3 步、2 次请求和 8 个输入 Token。去掉启动参数后，使用测试库和同一个模拟服务启动 HTTP 应用。无效密钥查询返回 401，本人提交返回 200 和 SUCCEEDED，可查到 1 次模型尝试，另一人的查询返回 404。
