package com.xq.miniagent.sandbox.service.impl;

import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.sandbox.SandboxFault;
import com.xq.miniagent.sandbox.SandboxFault.Kind;
import com.xq.miniagent.sandbox.SandboxGateway;
import com.xq.miniagent.sandbox.SandboxLease;
import com.xq.miniagent.sandbox.SandboxSettings;
import com.xq.miniagent.sandbox.entity.SandboxBinding;
import com.xq.miniagent.sandbox.entity.SandboxBinding.State;
import com.xq.miniagent.sandbox.service.SessionSandboxService;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.tool.ToolExecutionContext;
import com.xq.miniagent.tool.ToolFailure;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 单进程内串行准备和回收同一会话。所有权与创建状态持久化，外部调用不占队列锁。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SessionSandboxServiceImpl implements SessionSandboxService {
    private final SandboxStore store;
    private final SandboxGateway gateway;
    private final SandboxSettings settings;
    private final CheckpointCodec codec;
    private final Set<String> preparing = ConcurrentHashMap.newKeySet();
    private final ExecutorService maintenance = Executors.newVirtualThreadPerTaskExecutor();

    /** {@inheritDoc} 仅对明确尚未派发工具的临时故障重试。 */
    @Override
    public SandboxLease open(TaskRecord task) {
        if (!preparing.add(task.sessionId())) {
            throw new SandboxFault(Kind.UNCERTAIN);
        }
        try {
            for (int retry = 0; ; retry++) {
                try {
                    return acquire(task);
                } catch (SandboxFault failure) {
                    if (failure.kind() != Kind.UNAVAILABLE || retry >= settings.retries()) {
                        throw failure;
                    }
                    log.warn("沙箱尚未就绪，等待重试 retry={}", retry + 1);
                    try {
                        TimeUnit.MILLISECONDS.sleep(settings.delay().toMillis());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new SandboxFault(Kind.UNCERTAIN, interrupted);
                    }
                }
            }
        } finally {
            preparing.remove(task.sessionId());
        }
    }

    private SandboxLease acquire(TaskRecord task) {
        SandboxBinding binding = store.get(task.sessionId());
        // 正常交接在任务提交前清理。重启遇到未清理的连接不能直接复用。
        if (binding != null && (binding.getState() == State.RETIRING || binding.getState() == State.LEASED)) {
            retire(binding);
            binding = null;
        }
        if (binding == null) {
            return connect(task, create(task), false);
        }
        if (binding.getState() == State.CREATING) {
            reconcile(binding);
        }
        return connect(task, binding, true);
    }

    /** 重连发现原实例已到期时按需重建一次，不占用临时故障重试次数。 */
    private SandboxLease connect(TaskRecord task, SandboxBinding binding, boolean reconnect) {
        try {
            gateway.renew(binding.getTicket(), binding.getSandboxId());
            SandboxGateway.Channel channel = gateway.connect(binding.getTicket(), binding.getSandboxId());
            try {
                store.activate(binding, task);
                return new Lease(binding, task, channel);
            } catch (RuntimeException failure) {
                channel.close();
                throw failure;
            }
        } catch (SandboxFault failure) {
            if (failure.kind() == Kind.MISSING) {
                store.forget(binding);
                if (reconnect) {
                    return connect(task, create(task), false);
                }
                throw new SandboxFault(Kind.UNAVAILABLE, failure);
            }
            if (failure.kind() == Kind.REJECTED) {
                store.transition(binding, State.RETIRING);
            }
            throw failure;
        }
    }

    private SandboxBinding create(TaskRecord task) {
        SandboxBinding binding = store.reserve(task);
        try {
            binding.setSandboxId(gateway.create(binding.getTicket()));
        } catch (SandboxFault failure) {
            // 确认请求未被接受才能释放预留；响应丢失时绝不重新 POST。
            if (failure.kind() != Kind.UNCERTAIN) {
                store.forget(binding);
            }
            throw failure;
        }
        store.transition(binding, State.READY);
        return binding;
    }

    private void reconcile(SandboxBinding binding) {
        try {
            String id = gateway.find(binding.getTicket());
            if (id == null) {
                throw new SandboxFault(Kind.UNCERTAIN);
            }
            binding.setSandboxId(id);
            store.transition(binding, State.READY);
        } catch (SandboxFault failure) {
            throw new SandboxFault(Kind.UNCERTAIN, failure);
        }
    }

    private void retire(SandboxBinding binding) {
        if (binding.getState() != State.RETIRING) {
            store.transition(binding, State.RETIRING);
        }
        try {
            gateway.remove(binding.getTicket(), binding.getSandboxId());
            store.forget(binding);
        } catch (SandboxFault failure) {
            throw new SandboxFault(Kind.UNCERTAIN, failure);
        }
    }

    /** {@inheritDoc} 不等待特定会话的管理请求，避免阻塞其他会话的续期和任务扫描。 */
    @Override
    public void maintain() {
        try (TraceContext ignored = TraceContext.forTask(null, null)) {
            for (String session : store.listSessions(settings.idle().toMillis())) {
                if (preparing.add(session)) {
                    maintenance.execute(TraceContext.wrap(() -> maintainSession(session)));
                }
            }
        }
    }

    private void maintainSession(String session) {
        try {
            SandboxBinding binding = store.get(session);
            if (binding == null || binding.getState() == State.CREATING) {
                return;
            }
            if (binding.getState() == State.RETIRING
                    || store.retireIfIdle(binding, settings.idle().toMillis())) {
                retire(binding);
                return;
            }
            // 维护时即使实例已消失也要保留写入回执，直到恢复或下一次领取。
            gateway.renew(binding.getTicket(), binding.getSandboxId());
        } catch (RuntimeException failure) {
            log.warn("沙箱维护未确认，保留原绑定 type={}", failure.getClass().getSimpleName());
        } finally {
            preparing.remove(session);
        }
    }

    /** 应用停止时等待本次维护结束，未到期实例留给重启后的调度器。 */
    @PreDestroy
    public void stop() {
        maintenance.close();
    }

    /** 未经清理的连接只属于本次任务，不能流入重试或下一项任务。 */
    @RequiredArgsConstructor
    private final class Lease implements SandboxLease {
        private final SandboxBinding binding;
        private final TaskRecord task;
        private final SandboxGateway.Channel channel;
        private boolean closed;

        /** {@inheritDoc} */
        @Override
        public String read(String confirmed) {
            return run(SandboxGateway.Operation.READ, confirmed);
        }

        /** {@inheritDoc} */
        @Override
        public String write(String content) {
            return run(SandboxGateway.Operation.WRITE, content);
        }

        /** {@inheritDoc} */
        @Override
        public String currentTime() {
            return run(SandboxGateway.Operation.CLOCK, "");
        }

        private synchronized String run(SandboxGateway.Operation operation, String text) {
            requireOpen();
            try {
                // 旧文件可能含有当前部署的凭据，须在进入容器前拦截。
                codec.checkContent(text);
            } catch (IllegalArgumentException sensitive) {
                throw new ToolFailure("文件包含受保护的信息");
            }
            return channel.run(operation, text);
        }

        /** {@inheritDoc} */
        @Override
        public synchronized void commit(ToolExecutionContext context, String arguments, Runnable replace) {
            requireOpen();
            store.commit(binding, task, context, arguments, replace);
        }

        private void requireOpen() {
            if (closed) {
                throw new SandboxFault(Kind.REJECTED);
            }
        }

        /** {@inheritDoc} 在队列交接前续足空闲期。清理失败保留已确认的任务结果。 */
        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                channel.close();
                gateway.renew(binding.getTicket(), binding.getSandboxId());
                store.transition(binding, State.READY);
            } catch (RuntimeException failure) {
                log.warn("沙箱交接失败，禁止复用 type={}", failure.getClass().getSimpleName());
                try {
                    store.transition(binding, State.RETIRING);
                } catch (RuntimeException unavailable) {
                    log.error("未能标记停用，保留占用状态 type={}", unavailable.getClass().getSimpleName());
                }
            }
        }
    }
}
