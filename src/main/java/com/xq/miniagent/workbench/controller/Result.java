package com.xq.miniagent.workbench.controller;

/** 工作台 JSON 响应。code 为 0 表示成功，message 是公开说明，data 为结果或空值。 */
public record Result<T>(int code, String message, T data) {
    /** 包装正常结果，无正文数据的操作可传空值。 */
    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "成功", data);
    }
}
