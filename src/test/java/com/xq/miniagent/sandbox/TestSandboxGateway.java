package com.xq.miniagent.sandbox;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** 只替换容器服务，HTTP、数据库、队列、检查点及文件发布仍运行真实实现。 */
public final class TestSandboxGateway implements SandboxGateway {
    private final ConcurrentMap<String, String> instances = new ConcurrentHashMap<>();
    private SandboxGateway delegate;
    public final List<String> calls = new CopyOnWriteArrayList<>();
    public final AtomicInteger creations = new AtomicInteger();
    public final AtomicInteger renewals = new AtomicInteger();
    public final AtomicInteger attempts = new AtomicInteger();
    public volatile boolean offline;
    public volatile boolean unsafe;
    public volatile boolean loseCreate;
    public volatile boolean hideInstances;
    public volatile boolean dirty;
    public volatile boolean refuseDelete;
    public volatile boolean loseWrite;
    public volatile Runnable beforePublish;

    /** 真实模式保留故障注入点，所有成功操作必须经实际的 SDK。 */
    public void use(SandboxGateway gateway) {
        delegate = gateway;
    }

    /** 只回收本用例成功创建且尚未删除的真实实例。 */
    public void cleanup() {
        if (delegate != null) {
            instances.forEach(delegate::remove);
        }
    }

    /** {@inheritDoc} 可模拟创建成功后响应丢失。 */
    @Override
    public String create(String ticket) {
        attempts.incrementAndGet();
        if (offline) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
        }
        String id = delegate == null ? UUID.randomUUID().toString() : delegate.create(ticket);
        if (instances.putIfAbsent(ticket, id) != null) {
            throw new AssertionError("重复创建");
        }
        creations.incrementAndGet();
        if (loseCreate) {
            loseCreate = false;
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        }
        return id;
    }

    /** {@inheritDoc} */
    @Override
    public String find(String ticket) {
        if (offline) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
        }
        if (hideInstances) {
            return null;
        }
        return delegate == null ? instances.get(ticket) : delegate.find(ticket);
    }

    /** {@inheritDoc} */
    @Override
    public Channel connect(String ticket, String id) {
        if (unsafe) {
            if (delegate != null) {
                // 由真实管理面返回实例，再让生产代码识别绑定不符。
                return delegate.connect(UUID.randomUUID().toString(), id);
            }
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        if (!id.equals(instances.get(ticket))) {
            throw new SandboxFault(SandboxFault.Kind.MISSING);
        }
        Channel actual = delegate == null ? null : delegate.connect(ticket, id);
        return new Channel() {
            /** {@inheritDoc} */
            @Override
            public String run(Operation operation, String text) {
                calls.add(id + "/" + operation);
                String reply = actual == null ? simulate(operation, text) : actual.run(operation, text);
                if (operation == Operation.WRITE && loseWrite) {
                    throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
                }
                if (operation == Operation.WRITE && beforePublish != null) {
                    beforePublish.run();
                }
                return reply;
            }

            /** {@inheritDoc} */
            @Override
            public void close() {
                if (actual != null) {
                    actual.close();
                }
                if (dirty) {
                    throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
                }
            }
        };
    }

    private String simulate(Operation operation, String text) {
        return operation == Operation.CLOCK ? OffsetDateTime.now().toString() : text;
    }

    /** {@inheritDoc} */
    @Override
    public void renew(String ticket, String id) {
        if (!id.equals(instances.get(ticket))) {
            throw new SandboxFault(SandboxFault.Kind.MISSING);
        }
        if (delegate != null) {
            delegate.renew(ticket, id);
        }
        renewals.incrementAndGet();
    }

    /** {@inheritDoc} */
    @Override
    public void remove(String ticket, String id) {
        if (refuseDelete) {
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        }
        if (delegate != null && id.equals(instances.get(ticket))) {
            delegate.remove(ticket, id);
        }
        instances.remove(ticket, id);
    }
}
