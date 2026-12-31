package com.xq.miniagent.workbench.service;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.model.ModelFile;

import java.io.InputStream;
import java.util.List;

/** 版本存取接口。浏览器只接触标识与展示信息，模型原件仅在执行期间读入内存。 */
public interface AttachmentService {
    /** 文件版本号、展示名和实际字节数。 */
    record Item(String id, String name, int size, String task) {
    }

    /** 当前模型名称、单调递增版本及原件能力，不含地址或凭据。 */
    record Target(String name, long revision, boolean images, boolean files, boolean python) {
    }

    /** 读取发送前需向用户展示的模型。 */
    Target target();

    /** 为调用者暂存单个原件，输入流由调用方关闭。 */
    Item upload(String caller, String name, InputStream body);

    /** 仅在受理事务内绑定版本，调用者必须已锁定会话归属和模型。 */
    void bind(String caller, String task, AgentRequest request);

    /** 返回本人会话内可选的所有版本。 */
    List<Item> list(String caller, String session);

    /** 读取本人指定会话的某个版本，越权与不存在均返回未找到。 */
    byte[] download(String caller, String session, String id);

    /** 只取本任务已授权的输入，版本不符时停止派发。 */
    List<ModelFile> inputs(String task, List<String> expected);
}
