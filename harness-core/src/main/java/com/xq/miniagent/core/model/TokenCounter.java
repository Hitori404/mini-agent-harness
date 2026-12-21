package com.xq.miniagent.core.model;

/**
 * 按字符估算 Token 数，供上下文压缩和模型用量统计共用。
 */
public final class TokenCounter {

    /**
     * 只提供静态估算方法，禁止创建实例。无入参。
     */
    private TokenCounter() {
    }

    /**
     * 每四个 ASCII 字符约计一个 Token，其他字符每个约计一个 Token。
     *
     * @param text 待估算的文本
     * @return 向上取整的 Token 估算值，空字符串返回零
     */
    public static long Estimate(String text) {
        long asciiCount = 0;
        long otherCount = 0;
        int index = 0;
        // 按完整字符统计，避免将一个表情符号的两个编码单元重复计数。
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            if (codePoint < 128) {
                asciiCount++;
            } else {
                otherCount++;
            }
            index += Character.charCount(codePoint);
        }
        return otherCount + (asciiCount + 3) / 4;
    }
}
