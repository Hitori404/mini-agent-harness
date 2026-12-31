package com.xq.miniagent.workbench.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 模型配置与全局受理锁的访问接口，密钥列只允许写入密文。 */
public interface ModelMapper {
    /** 查询唯一的生效配置和版本。 */
    State current();

    /** 读取最近受理时的目标摘要，升级前的旧任务可为空。 */
    String acceptedEndpoint(String sessionId);

    /** 受理持有共享锁直到事务结束，模型修改使用排他锁。 */
    State lock(boolean exclusive);

    /** 检查全库非终态任务，不读取任何任务内容。 */
    boolean busy();

    /** 返回已保存的配置，供后端解密或转换为不含密钥的投影。 */
    List<Stored> profiles();

    /** 按编号读取已保存的配置，不存在返回空值。 */
    Stored find(String id);

    /** 保存由服务端生成编号的配置或更新已核实的原配置。 */
    int save(Stored profile);

    /** 与模型配置同一事务保存能力，缺少能力记录的旧配置仍使用整包。 */
    int saveCapabilities(Stored profile);

    /** 在排他锁下更新生效配置并递增版本，返回更新行数。 */
    int activate(@Param("id") String id);

    /** 当前配置编号和单调递增的版本，同一地址切走再切回也会使旧确认失效。 */
    record State(String id, long revision) {
    }

    /** 数据库内部投影，包含配置编号、显示名、地址、模型名、Token 容量和认证加密后的密钥。 */
    record Stored(String id, String name, String url, String model, int contextTokens, String encryptedKey,
                  boolean streaming, boolean tools, boolean images, boolean files) {
        /** 兼容无扩展能力的旧配置。 */
        public Stored(String id, String name, String url, String model, int contextTokens, String encryptedKey) {
            this(id, name, url, model, contextTokens, encryptedKey, false, true, false, false);
        }
    }
}
