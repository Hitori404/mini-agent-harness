package com.xq.miniagent.model;

/** 只在单次模型请求内使用的原件，禁止写入检查点。名称为展示名，类型为 MIME 类型。 */
public record ModelFile(String id, String name, String type, byte[] data) {
    /** 不打印文件内容和文件名。 */
    @Override
    public String toString() {
        return "模型附件";
    }
}
