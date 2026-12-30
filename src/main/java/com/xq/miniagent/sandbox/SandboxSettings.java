package com.xq.miniagent.sandbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/**
 * 隔离服务连接和租期。地址、凭据及受控目标仅从部署环境获取，禁止打印配置对象。
 * @param url 可信管理服务根地址，仅本机允许明文 HTTP
 * @param key 管理密钥
 * @param image 受信任的 Python 运行镜像
 * @param probe 部署方提供的可达 IPv4 测试地址与 TCP 端口
 * @param idle 队列清空后的保留时间
 * @param ttl 创建和续期的有效期
 * @param interval 续期与回收检查周期
 * @param timeout 就绪与单次调用的超时
 * @param retries 确认未派发时允许的额外准备次数
 * @param delay 重试与核对创建结果的间隔
 */
@ConfigurationProperties("agent.sandbox")
public record SandboxSettings(@DefaultValue("") String url, @DefaultValue("") String key,
                              @DefaultValue("") String image, @DefaultValue("") String probe,
                              @DefaultValue("30m") Duration idle, @DefaultValue("60m") Duration ttl,
                              @DefaultValue("5m") Duration interval, @DefaultValue("20s") Duration timeout,
                              @DefaultValue("2") int retries, @DefaultValue("1s") Duration delay) {
    /** 校验时间窗口，至少预留一次续期机会。 */
    public SandboxSettings {
        if (idle.toMillis() < 1 || interval.toMillis() < 1 || timeout.toSeconds() < 1 || delay.toMillis() < 1
                || ttl.toSeconds() < 60 || ttl.toSeconds() <= idle.plus(interval).toSeconds()
                || retries < 0 || retries > 20) {
            throw new IllegalArgumentException("沙箱时限或重试参数不合法");
        }
    }

    /** 缺配置仍可使用直接 Java 入口，HTTP 任务在发起任何调用前失败。 */
    URI endpoint() {
        if (url.isBlank() || image.isBlank() || key.isBlank()
                || !probe.matches("(?:[0-9]{1,3}[.]){3}[0-9]{1,3}:[1-9][0-9]{0,4}")) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        String[] parts = probe.split("[.:]");
        for (int i = 0; i < 4; i++) {
            if (Integer.parseInt(parts[i]) > 255 || parts[i].length() > 1 && parts[i].startsWith("0")) {
                throw new SandboxFault(SandboxFault.Kind.REJECTED);
            }
        }
        if (Integer.parseInt(parts[4]) > 65535 || "127".equals(parts[0]) || "0".equals(parts[0])) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException failure) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED, failure);
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !uri.getPath().matches("/?") || uri.getPort() > 65535
                || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())
                && "127.0.0.1".equals(uri.getHost()))) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        return uri;
    }

    /** 不允许日志或断言展示管理凭据。 */
    @Override
    public String toString() {
        return "SandboxSettings[已隐藏]";
    }
}
