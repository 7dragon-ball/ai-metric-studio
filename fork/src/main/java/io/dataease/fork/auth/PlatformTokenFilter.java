package io.dataease.fork.auth;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.auth.bo.TokenUserBO;
import io.dataease.constant.AuthConstant;
import io.dataease.fork.auth.PlatformPermissionClient.PermissionData;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.context.ForkRequestContext;
import io.dataease.fork.context.ForkUserContext;
import io.dataease.fork.platform.PlatformHttpClient;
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
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

public class PlatformTokenFilter implements Filter {

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();

    private final ForkProperties properties;
    private final PlatformPermissionClient permissionClient;
    private final RestTemplate restTemplate;
    private final Gson gson = new Gson();
    private final Map<String, CachedProfile> validateCache = new ConcurrentHashMap<>();

    public PlatformTokenFilter(ForkProperties properties, PlatformPermissionClient permissionClient) {
        this.properties = properties;
        this.permissionClient = permissionClient;
        this.restTemplate = PlatformHttpClient.newRestTemplate();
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
            user.setDefaultOid(properties.getDefaultOid());
            UserUtils.setUserInfo(user);

            // Metric 侧租户常量化，不按平台登录租户解析
            ForkRequestContext.setTenantId(StringUtils.defaultIfBlank(properties.getDefaultTenantId(), "1"));
            ForkRequestContext.setLevel(resolveAdminLevel(profile));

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
                || path.startsWith("/static-resource/")
                || (properties.isSwaggerEnabled() && isSwaggerPath(path));
    }

    /** Knife4j / springdoc，与 DataEase WhitelistUtils 对齐，便于内网调试 API */
    private static boolean isSwaggerPath(String path) {
        return path.equals("/doc.html")
                || path.equals("/swagger-ui.html")
                || path.startsWith("/swagger-ui/")
                || path.equals("/swagger-resources")
                || path.startsWith("/swagger-resources/")
                || path.equals("/v3/api-docs")
                || path.startsWith("/v3/api-docs/")
                || path.startsWith("/webjars/");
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
        // 与平台 SPA / ETL 一致：access-token
        String platformToken = request.getHeader("access-token");
        if (StringUtils.isNotBlank(platformToken)) {
            return platformToken.trim();
        }
        return null;
    }

    /**
     * 仅 users.special=1 视为管理员（level=1）。
     * validate 响应经 Gson 反序列化为 Map 时，数字会变成 Double（如 1.0），
     * 不能用 {@code StringUtils.isNumeric}（对 "1.0" 返回 false）。
     */
    private static int resolveAdminLevel(Map<String, Object> profile) {
        Object special = profile.get("special");
        if (special == null) {
            return 0;
        }
        if (special instanceof Number) {
            return ((Number) special).intValue() == 1 ? 1 : 0;
        }
        String text = String.valueOf(special).trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return Double.parseDouble(text) == 1d ? 1 : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private Map<String, Object> validateWithPlatform(String token) {
        long ttlSeconds = properties.getTokenValidateCacheTtlSeconds();
        if (ttlSeconds > 0) {
            CachedProfile cached = validateCache.get(token);
            long now = System.currentTimeMillis();
            if (cached != null && cached.expiresAt > now) {
                return cached.profile;
            }
        }
        Map<String, Object> profile = fetchValidateProfile(token);
        if (profile != null && ttlSeconds > 0) {
            validateCache.put(token, new CachedProfile(profile, System.currentTimeMillis() + ttlSeconds * 1000L));
            if (validateCache.size() > 10_000) {
                validateCache.clear();
            }
        }
        return profile;
    }

    private Map<String, Object> fetchValidateProfile(String token) {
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

    private static final class CachedProfile {
        private final Map<String, Object> profile;
        private final long expiresAt;

        private CachedProfile(Map<String, Object> profile, long expiresAt) {
            this.profile = profile;
            this.expiresAt = expiresAt;
        }
    }
}
