package com.xq.miniagent.common.logging;

import org.slf4j.MDC;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** 限定当前线程的日志上下文。作用域须在创建它的线程上按逆序关闭。 */
public final class TraceContext implements AutoCloseable {
    private static final String TRACE_ID = "traceId";
    private static final String TASK_ID = "taskId";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

    private final Map<String, String> previous = MDC.getCopyOfContextMap();

    private TraceContext() {
    }

    /**
     * 在现有上下文上设置本次调用的标识。独立调用的标识可能来自外部，日志不接受控制字符等任意文本。
     * @param traceId 原受理编号或本次请求编号，缺失或不适合记录时生成新编号
     * @param taskId 当前任务编号，缺失或不适合记录时清除上层任务编号
     * @return 负责恢复原上下文的作用域
     */
    public static TraceContext forTask(String traceId, String taskId) {
        TraceContext context = new TraceContext();
        MDC.put(TRACE_ID, isSafeId(traceId) ? traceId : UUID.randomUUID().toString());
        if (isSafeId(taskId)) {
            MDC.put(TASK_ID, taskId);
        } else {
            MDC.remove(TASK_ID);
        }
        return context;
    }

    /** 返回当前作用域的追踪编号。未建立作用域时返回空。 */
    public static String traceId() {
        return MDC.get(TRACE_ID);
    }

    /**
     * 在提交线程捕获上下文，执行时临时替换工作线程的上下文，正常结束和抛出异常时都恢复原值。
     * @param work 待执行的任务，异常原样交给执行器处理
     * @return 可以交给线程或线程池的任务
     */
    public static Runnable wrap(Runnable work) {
        Map<String, String> snapshot = MDC.getCopyOfContextMap();
        return () -> {
            try (TraceContext ignored = new TraceContext()) {
                install(snapshot);
                work.run();
            }
        };
    }

    /** 恢复进入作用域之前的全部字段，避免复用线程时串入其他请求的信息。 */
    @Override
    public void close() {
        install(previous);
    }

    private static boolean isSafeId(String id) {
        return id != null && SAFE_ID.matcher(id).matches();
    }

    private static void install(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            MDC.clear();
        } else {
            MDC.setContextMap(values);
        }
    }
}
