package com.xq.miniagent.sandbox;

/** 以随机创建标识管理实例。异常统一转成 SandboxFault，禁止调用方传入命令或挂载。 */
public interface SandboxGateway {
    /** 模型只能触发以下三项内置操作。 */
    enum Operation {
        /** 读取已同步的文本。 */
        READ,
        /** 写入并返回待复核的文本。 */
        WRITE,
        /** 读取带应用时区偏移量的时间。 */
        CLOCK
    }

    /** 已核实隔离与身份的单次任务连接。 */
    interface Channel extends AutoCloseable {
        /** 在容器执行固定操作，正文不得超过 64 KiB。结果异常时停用连接。 */
        String run(Operation operation, String text);

        /** 核对进程、临时文件并关闭连接，清理无法确认时抛出异常。 */
        @Override
        void close();
    }

    /** 仅首次创建调用一次，响应丢失必须按原 ticket 查找。 */
    String create(String ticket);

    /** 按唯一创建标识查找实例，未查到返回空值，不能据此推断创建已失败。 */
    String find(String ticket);

    /** 复核指定实例的标识、就绪状态及隔离后返回本次任务连接。 */
    Channel connect(String ticket, String id);

    /** 核对身份后续期，剩余时间不足时抛出异常。 */
    void renew(String ticket, String id);

    /** 核对身份后停用，只有已确认实例不存在才能正常返回。 */
    void remove(String ticket, String id);
}
