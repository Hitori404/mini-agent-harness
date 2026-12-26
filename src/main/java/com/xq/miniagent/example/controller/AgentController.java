package com.xq.miniagent.example.controller;

import com.xq.miniagent.core.Agent;
import com.xq.miniagent.core.AgentRequest;
import com.xq.miniagent.core.AgentResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * 接收 HTTP 任务请求，为一次调用分配请求编号，并返回回答或可定位的错误。
 */
@RestController
public class AgentController {

    private static final Logger logger = LoggerFactory.getLogger(AgentController.class);
    private final Agent agent;

    /**
     * 绑定当前应用使用的 Agent。
     *
     * @param agent 任务执行接口
     */
    public AgentController(Agent agent) {
        this.agent = agent;
    }

    /**
     * 运行一次任务，记录请求编号和用量，避免在日志中写入消息正文和密钥。
     *
     * @param agentRequest 会话标识、用户消息和可选技能
     * @return 成功时返回任务结果，失败时返回请求编号和错误信息
     */
    @PostMapping("/agent/run")
    public ResponseEntity<?> Run(@RequestBody AgentRequest agentRequest) {
        String traceId = UUID.randomUUID().toString();
        logger.info("traceId={} 开始任务", traceId);
        try {
            AgentResult result = agent.Run(agentRequest, traceId);
            logger.info("traceId={} 完成任务 inputTokens={} outputTokens={} estimated={} cost={}",
                    traceId, result.inputTokens(), result.outputTokens(), result.estimated(), result.cost());
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException exception) {
            return Error(traceId, 400, exception.getMessage());
        } catch (IllegalStateException exception) {
            return Error(traceId, 502, exception.getMessage());
        } catch (RuntimeException exception) {
            logger.error("traceId={} 异常类型={}", traceId, exception.getClass().getName());
            return Error(traceId, 500, "任务执行异常，请通过请求编号检查服务日志。");
        }
    }

    /**
     * 将失败的请求与日志关联。
     *
     * @param traceId 请求编号
     * @param status HTTP 状态码
     * @param message 可展示的错误提示
     * @return 含错误信息的 JSON 响应
     */
    private ResponseEntity<?> Error(String traceId, int status, String message) {
        logger.warn("traceId={} 任务失败 status={}", traceId, status);
        return ResponseEntity.status(status).body(Map.of("traceId", traceId, "error", message));
    }
}
