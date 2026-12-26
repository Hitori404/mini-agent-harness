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
