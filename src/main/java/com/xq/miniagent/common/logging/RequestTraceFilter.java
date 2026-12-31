package com.xq.miniagent.common.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 在参数绑定之前生成每次请求独立的追踪编号，使绑定失败与正常响应遵循同一约定。 */
@Component
public class RequestTraceFilter extends OncePerRequestFilter {

    /** 在请求结束或抛出异常时恢复容器线程的上下文。 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try (TraceContext ignored = TraceContext.forTask(null, null)) {
            if (request.getRequestURI().startsWith(request.getContextPath() + "/agent/")) {
                response.setHeader("Cache-Control", "no-store");
            }
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Referrer-Policy", "no-referrer");
            response.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; "
                    + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; "
                    + "base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
            chain.doFilter(request, response);
        }
    }
}
