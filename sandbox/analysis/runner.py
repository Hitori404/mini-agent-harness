"""仅在一次性 OpenSandbox 工作负载内由固定入口启动。"""
import ctypes
import errno
import json
import os
import resource
import sys
from pathlib import Path


def isolate():
    status = dict(line.split(":", 1) for line in Path("/proc/self/status").read_text().splitlines() if ":" in line)
    if (os.getuid() != 65534 or os.getgid() != 65534 or int(status["CapEff"], 16)
            or int(status["NoNewPrivs"]) != 1 or Path("/var/run/docker.sock").exists()
            or os.environ.get("EXPECTED_INSTANCE") != os.environ.get("OPENSANDBOX_ID")
            or not os.environ.get("EXPECTED_INSTANCE")):
        raise RuntimeError("isolation")
    # 所有可继承句柄均关闭。容器出网策略之外，再由内核拒绝建连、启动其他程序及访问其他进程。
    os.closerange(3, 65536)
    os.environ.clear()
    os.environ.update(HOME=os.getcwd(), TMPDIR=os.getcwd(), MPLCONFIGDIR="/tmp/.mpl",
                      MPLBACKEND="Agg", OPENBLAS_NUM_THREADS="1", PIP_NO_INDEX="1")
    resource.setrlimit(resource.RLIMIT_CPU, (55, 55))
    resource.setrlimit(resource.RLIMIT_FSIZE, (10_000_000, 10_000_000))
    resource.setrlimit(resource.RLIMIT_NOFILE, (128, 128))
    lib = ctypes.CDLL("libseccomp.so.2")
    lib.seccomp_init.restype = ctypes.c_void_p
    ctx = ctypes.c_void_p(lib.seccomp_init(0x7fff0000))
    if not ctx:
        raise RuntimeError("isolation")
    for name in ("socket", "socketpair", "connect", "execve", "execveat", "clone", "clone3", "fork", "vfork",
                 "ptrace", "process_vm_readv", "process_vm_writev", "io_uring_setup", "kill", "pidfd_open",
                 "unshare", "setns", "mount", "bpf", "open_by_handle_at"):
        number = lib.seccomp_syscall_resolve_name(name.encode())
        if number < 0 or lib.seccomp_rule_add(ctx, 0x50000 | errno.EPERM, number, 0):
            raise RuntimeError("isolation")
    if lib.seccomp_load(ctx):
        raise RuntimeError("isolation")
    lib.seccomp_release(ctx)


def main():
    # 用户代码的标准流不会进入控制面日志，分析结果通过声明的文件交付。
    with open(os.devnull, "wb") as sink:
        os.dup2(sink.fileno(), 1)
        os.dup2(sink.fileno(), 2)
    isolate()
    spec = json.loads(Path("../job.json").read_bytes())
    inputs = {item["id"]: Path("../input") / item["id"] for item in spec["inputs"]}
    # 文件路径由控制端分配，输入名称不进入脚本。任何未列入清单的输出均拒绝发布。
    program = compile(spec["code"], "<analysis>", "exec")
    exec(program, {"inputs": inputs, "outputs": tuple(spec["outputs"]), "__name__": "__main__"})


if __name__ == "__main__":
    try:
        main()
    except BaseException:
        sys.exit(1)
