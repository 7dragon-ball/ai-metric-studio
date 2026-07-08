package io.dataease.fork.license;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 与 Simple-ETL {@code LicenseFilter} 对齐：除 health 外所有请求校验 license-agent。
 */
@Component
public class LicenseFilter implements Filter {

    private static final Set<String> SKIP_SUFFIX = Set.of("/health");

    private final LicenseAgentClient licenseAgentClient;

    public LicenseFilter(LicenseAgentClient licenseAgentClient) {
        this.licenseAgentClient = licenseAgentClient;
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) resp;

        if (shouldSkip(request.getRequestURI())) {
            chain.doFilter(req, resp);
            return;
        }

        if (!licenseAgentClient.isLicensed()) {
            sendForbidden(response, "数据增强服务未授权或 license 已过期，请在平台增值服务中导入 License");
            return;
        }

        chain.doFilter(req, resp);
    }

    private boolean shouldSkip(String uri) {
        if (uri == null || uri.isBlank()) {
            return false;
        }
        String path = uri;
        String contextPath = "/api/ai-metric-studio";
        if (path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        for (String suffix : SKIP_SUFFIX) {
            if (path.equals(suffix) || path.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private void sendForbidden(HttpServletResponse response, String msg) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":403,\"message\":\"" + msg + "\",\"data\":null}");
    }
}
