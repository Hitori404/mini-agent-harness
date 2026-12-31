package com.xq.miniagent.workbench.enums;

import com.xq.miniagent.common.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** 工作台的公开错误，消息不包含地址、凭据或其他身份的资源。 */
@Getter
@RequiredArgsConstructor
public enum WorkbenchErrorCode implements ErrorCode {
    /** 调用者未获部署方授权。 */
    FORBIDDEN(30001, "无模型管理权限。", HttpStatus.FORBIDDEN),
    /** 不区分不存在和不属于本人。 */
    MISSING(30002, "记录不存在。", HttpStatus.NOT_FOUND),
    /** 归档前需要完成会话内全部任务。 */
    ACTIVE(30003, "会话中还有未结束的任务。", HttpStatus.CONFLICT),
    /** 只允许向已恢复的会话发送新消息。 */
    ARCHIVED(30004, "请先恢复归档的会话。", HttpStatus.CONFLICT),
    /** 全库检查，不泄露具体阻塞者。 */
    BUSY(30005, "还有未结束的任务，暂时不能修改模型配置。", HttpStatus.CONFLICT),
    /** 新地址需要所有者逐会话确认。 */
    CONFIRM(30006, "模型服务地址已改变，请重新确认续聊。", HttpStatus.CONFLICT),
    /** 同一凭据不能跨地址使用。 */
    KEY(30007, "请为此地址提供独立的模型密钥。", HttpStatus.BAD_REQUEST),
    /** 附件按实际字节计数。 */
    TOO_LARGE(30008, "每个文件最多 10,000,000 字节。", HttpStatus.CONTENT_TOO_LARGE),
    /** 扩展名或文件格式不支持。 */
    FORMAT(30009, "不支持此文件名或格式。", HttpStatus.BAD_REQUEST),
    /** 在受理锁中复核发送时展示的模型版本。 */
    MODEL_CHANGED(30010, "当前模型已更改，请核对附件与模型后重新发送。", HttpStatus.CONFLICT),
    /** 不允许擅自摘要、换服务或忽略附件。 */
    INPUT_UNSUPPORTED(30011, "当前模型不支持所选图片或文件。", HttpStatus.BAD_REQUEST),
    /** 在调用模型前拒绝容量不足的消息。 */
    INPUT_FULL(30012, "所选原件超出当前模型的输入容量。", HttpStatus.BAD_REQUEST);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;
}
