package com.xq.miniagent.sandbox;

import com.alibaba.opensandbox.sandbox.Sandbox;
import com.alibaba.opensandbox.sandbox.SandboxManager;
import com.alibaba.opensandbox.sandbox.config.ConnectionConfig;
import com.alibaba.opensandbox.sandbox.domain.exceptions.SandboxException;
import com.alibaba.opensandbox.sandbox.domain.exceptions.SandboxNotFoundException;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.PagedSandboxInfos;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.SandboxFilter;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.SandboxInfo;
import com.alibaba.opensandbox.sandbox.transport.RetryPolicy;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 使用官方 SDK 管理、连接实例。创建单独发送一次，以便先保存实例编号再等待就绪。 */
@Component
@EnableConfigurationProperties(SandboxSettings.class)
public final class OpenSandboxGateway implements SandboxGateway {
    private static final String TICKET = "mini-agent-ticket";
    private static final String ROOT = "/v1/sandboxes";
    private final SandboxSettings settings;
    private final ObjectMapper mapper;
    private final HttpClient control;

    /** 创建只访问受信任管理端点的客户端，不跟随重定向。 */
    public OpenSandboxGateway(SandboxSettings settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
        control = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.timeout()).build();
    }

    /** 关闭本应用持有的管理连接，保留仍在租期内的实例。 */
    @PreDestroy
    public void close() {
        control.close();
    }

    private ConnectionConfig connection() {
        URI uri = settings.endpoint();
        return ConnectionConfig.builder().domain(uri.getAuthority()).protocol(uri.getScheme())
                .apiKey(settings.key()).requestTimeout(settings.timeout()).disableMetrics(true)
                .retryPolicy(RetryPolicy.disabled()).build();
    }

    /** {@inheritDoc} 不将会话、调用方、宿主路径或密钥带入镜像、环境和元数据。 */
    @Override
    public String create(String ticket) {
        CreateRequest body = new CreateRequest(new Image(settings.image()), List.of("sleep", "infinity"),
                settings.ttl().toSeconds(), new Resources("1", ticket.startsWith("analysis-") ? "1Gi" : "256Mi"), Map.of(TICKET, ticket),
                new Policy("deny", List.of()));
        HttpRequest request = request(ROOT).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body))).build();
        HttpResponse<String> response = send(request, SandboxFault.Kind.UNCERTAIN);
        if (response.statusCode() == 429) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
        }
        if (response.statusCode() >= 400 && response.statusCode() < 500 && response.statusCode() != 408) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        if (response.statusCode() != 202 && response.statusCode() != 201 && response.statusCode() != 200) {
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        }
        Created created = decode(response, Created.class, SandboxFault.Kind.UNCERTAIN);
        if (created.id() == null || !created.id().matches("[a-zA-Z0-9_-]{1,128}")) {
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        }
        return created.id();
    }

    /** 创建成功但未收到完整结果时保留预留。策略响应格式不可信时直接拒绝执行。 */
    private <T> T decode(HttpResponse<String> response, Class<T> type, SandboxFault.Kind kind) {
        try {
            T result = mapper.readValue(response.body(), type);
            if (result == null) {
                throw new SandboxFault(kind);
            }
            return result;
        } catch (JacksonException failure) {
            throw new SandboxFault(kind, failure);
        }
    }

    /** {@inheritDoc} 找到多个或响应与创建标识不一致时拒绝自动选择。 */
    @Override
    public String find(String ticket) {
        return manage(manager -> {
            SandboxFilter filter = SandboxFilter.builder().metadata(Map.of(TICKET, ticket)).pageSize(2).build();
            PagedSandboxInfos page = manager.listSandboxInfos(filter);
            if (page.getPagination().getTotalItems() != page.getSandboxInfos().size()
                    || page.getSandboxInfos().size() > 1) {
                throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
            }
            if (page.getSandboxInfos().isEmpty()) {
                return null;
            }
            SandboxInfo info = page.getSandboxInfos().getFirst();
            requireOwner(info, ticket);
            return info.getId();
        });
    }

    /** {@inheritDoc} 必须先核对控制面身份，再连接数据面，以免将文件送入错误实例。 */
    @Override
    public Channel connect(String ticket, String id) {
        SandboxInfo info = manage(manager -> manager.getSandboxInfo(id));
        requireOwner(info, ticket);
        if (!"Running".equals(info.getStatus().getState())) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
        }
        if (info.getImage() == null || !settings.image().equals(info.getImage().getImage())
                || !id.equals(info.getId()) || info.getExpiresAt() == null) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        checkPolicy(id);
        try {
            Sandbox sandbox = Sandbox.connector().connectionConfig(connection()).sandboxId(id)
                    .connectTimeout(settings.timeout()).connect();
            try {
                return new OpenSandboxChannel(sandbox, settings);
            } catch (RuntimeException failure) {
                sandbox.close();
                throw failure;
            }
        } catch (SandboxException failure) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE, failure);
        }
    }

    /** SDK 的策略模型只有规则，额外核实控制面返回的实际执行模式，拒绝仅 DNS 过滤。 */
    private void checkPolicy(String id) {
        HttpResponse<String> response = send(request(ROOT + "/" + id + "/networkpolicy").GET().build(),
                SandboxFault.Kind.UNAVAILABLE);
        if (response.statusCode() != 200) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
        }
        PolicyStatus status = decode(response, PolicyStatus.class, SandboxFault.Kind.REJECTED);
        if (!"ok".equals(status.status()) || !"deny_all".equals(status.mode())
                || !"dns+nft".equals(status.enforcementMode()) || status.policy() == null
                || !"deny".equals(status.policy().defaultAction()) || !List.of().equals(status.policy().egress())) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(settings.endpoint().resolve(path)).timeout(settings.timeout())
                .header("OPEN-SANDBOX-API-KEY", settings.key());
    }

    private HttpResponse<String> send(HttpRequest request, SandboxFault.Kind uncertain) {
        try {
            return control.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException refused) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE, refused);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxFault(uncertain, interrupted);
        } catch (IOException failure) {
            throw new SandboxFault(uncertain, failure);
        }
    }

    /** {@inheritDoc} */
    @Override
    public void renew(String ticket, String id) {
        manage(manager -> {
            requireOwner(manager.getSandboxInfo(id), ticket);
            OffsetDateTime end = manager.renewSandbox(id, settings.ttl()).getExpiresAt();
            if (end.isBefore(OffsetDateTime.now().plus(settings.idle()))) {
                throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE);
            }
            return end;
        });
    }

    /** {@inheritDoc} 接受删除请求不等于已停用，必须再查到实例消失。 */
    @Override
    public void remove(String ticket, String id) {
        try {
            manage(manager -> {
                requireOwner(manager.getSandboxInfo(id), ticket);
                manager.killSandbox(id);
                return manager.getSandboxInfo(id);
            });
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        } catch (SandboxFault failure) {
            if (failure.kind() != SandboxFault.Kind.MISSING) {
                throw failure;
            }
        }
    }

    private void requireOwner(SandboxInfo info, String ticket) {
        if (info.getMetadata() == null || !ticket.equals(info.getMetadata().get(TICKET))) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
    }

    private <T> T manage(Function<SandboxManager, T> action) {
        try (SandboxManager manager = SandboxManager.builder().connectionConfig(connection()).build()) {
            return action.apply(manager);
        } catch (SandboxNotFoundException missing) {
            // SDK 只在返回 SANDBOX_NOT_FOUND 时使用该类型。代理或路由的普通 404 不能解锁。
            throw new SandboxFault(SandboxFault.Kind.MISSING, missing);
        } catch (SandboxException failure) {
            throw new SandboxFault(SandboxFault.Kind.UNAVAILABLE, failure);
        }
    }

    /** 创建请求固定字段。不提供任意命令、网络例外、挂载或环境变量入口。 */
    private record CreateRequest(Image image, List<String> entrypoint, long timeout, Resources resourceLimits,
                                 Map<String, String> metadata, Policy networkPolicy) {
    }

    /** 部署方指定的镜像。 */
    private record Image(String uri) {
    }

    /** CPU 核数和内存限制。 */
    private record Resources(String cpu, String memory) {
    }

    /** 只接受拒绝全部出网且例外列表为空的策略。 */
    private record Policy(String defaultAction, List<String> egress) {
    }

    /** 管理服务返回的实际网络策略。 */
    private record PolicyStatus(String status, String mode, String enforcementMode, Policy policy) {
    }

    /** 首次创建返回的远端实例号。 */
    private record Created(String id) {
    }
}
