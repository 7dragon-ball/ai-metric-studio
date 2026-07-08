package io.dataease.fork.auth;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.auth.bo.TokenUserBO;
import io.dataease.constant.AuthConstant;
import io.dataease.fork.auth.PlatformPermissionClient.PermissionData;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.context.ForkRequestContext;
import io.dataease.fork.context.ForkUserContext;
import io.dataease.fork.platform.PlatformHttpClients;
import io.dataease.utils.UserUtils;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
public class PlatformTokenFilter implements Filter {

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();

    private final ForkProperties properties;
    private final PlatformPermissionClient permissionClient;
    private final RestTemplate restTemplate;
    private final Gson gson = new Gson();

    public PlatformTokenFilter(ForkProperties properties, PlatformPermissionClient permissionClient) {
        this.properties = properties;
        this.permissionClient = permissionClient;
        this.restTemplate = PlatformHttpClients.newRestTemplate();
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;
        String method = request.getMethod();
        if (StringUtils.equalsIgnoreCase("OPTIONS", method)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }

        String uri = request.getRequestURI();
        if (isWhitelisted(uri)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }

        String token = resolveToken(request);
        if (StringUtils.isBlank(token)) {
            writeUnauthorized(response, "未提供认证令牌");
            return;
        }

        try {
            Map<String, Object> profile = validateWithPlatform(token);
            if (profile == null || profile.get("userId") == null) {
                writeUnauthorized(response, "令牌无效");
                return;
            }

            TokenUserBO user = new TokenUserBO();
            try {
                user.setUserId(Long.parseLong(String.valueOf(profile.get("userId"))));
            } catch (NumberFormatException ex) {
                writeUnauthorized(response, "用户标识无效");
                return;
            }
            Object oid = profile.get("oid");
            if (oid != null && StringUtils.isNumeric(String.valueOf(oid))) {
                user.setDefaultOid(Long.parseLong(String.valueOf(oid)));
            } else {
                user.setDefaultOid(1L);
            }
            UserUtils.setUserInfo(user);

            Object tenantId = profile.get("tenantId");
            if (tenantId != null) {
                ForkRequestContext.setTenantId(String.valueOf(tenantId));
            }
            Object level = profile.get("level");
            if (level != null && StringUtils.isNumeric(String.valueOf(level))) {
                ForkRequestContext.setLevel(Integer.parseInt(String.valueOf(level)));
            }

            Object username = profile.get("username");
            if (username == null) {
                username = profile.get("userName");
            }
            if (username == null || StringUtils.isBlank(String.valueOf(username))) {
                writeUnauthorized(response, "用户标识无效");
                return;
            }
            String usernameText = String.valueOf(username);
            ForkRequestContext.setUsername(usernameText);

            PermissionData permission = permissionClient.getPermission(usernameText);
            ForkUserContext.set(
                    String.valueOf(profile.get("userId")),
                    usernameText,
                    permission.source,
                    permission.resource,
                    permission.isAll);
            ForkRequestContext.markAuthenticated();

            chain.doFilter(servletRequest, servletResponse);
        } catch (RestClientException ex) {
            writeUnauthorized(response, "平台鉴权失败: " + ex.getMessage());
        } finally {
            UserUtils.removeUser();
            ForkRequestContext.clear();
            ForkUserContext.clear();
        }
    }

    private boolean isWhitelisted(String uri) {
        if (StringUtils.isBlank(uri)) {
            return false;
        }
        String path = uri;
        String contextPath = "/api/ai-metric-studio";
        if (path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (path.startsWith("/de2api")) {
            path = path.substring("/de2api".length());
        }
        return path.equals("/health")
                || path.startsWith("/health/")
                || path.startsWith("/inner/")
                || path.startsWith("/static-resource/");
    }

    private String resolveToken(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (StringUtils.isNotBlank(authorization) && authorization.startsWith("Bearer ")) {
            return authorization.substring(7).trim();
        }
        String deToken = request.getHeader(AuthConstant.TOKEN_KEY);
        if (StringUtils.isNotBlank(deToken)) {
            return deToken.trim();
        }
        return null;
    }

    private Map<String, Object> validateWithPlatform(String token) {
        String base = StringUtils.removeEnd(properties.getPlatform().getUrl(), "/");
        String url = base + "/api/inner/user/validate?token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("application/json"));
        ResponseEntity<String> entity = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        if (!entity.getStatusCode().is2xxSuccessful() || entity.getBody() == null) {
            return null;
        }
        Map<String, Object> body = gson.fromJson(entity.getBody(), MAP_TYPE);
        if (body == null) {
            return null;
        }
        Object data = body.get("data");
        if (data instanceof Map<?, ?> dataMap) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) dataMap;
            return cast;
        }
        return body;
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":401,\"message\":\"" + message + "\",\"data\":null}");
    }
}
