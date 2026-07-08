package io.dataease.fork.platform;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.platform.PlatformHttpClients;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

@Component
public class PlatformHttpClient {

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();
    private static final Type LIST_MAP_TYPE = new TypeToken<List<Map<String, Object>>>() {
    }.getType();

    private final ForkProperties properties;
    private final RestTemplate restTemplate;
    private final Gson gson = new Gson();

    public PlatformHttpClient(ForkProperties properties) {
        this.properties = properties;
        this.restTemplate = PlatformHttpClients.newRestTemplate();
    }

    public Map<String, Object> getMap(String path, Map<String, String> query) {
        String url = buildUrl(path, query);
        ResponseEntity<String> response = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(jsonHeaders()), String.class);
        return unwrap(response.getBody());
    }

    public List<Map<String, Object>> getList(String path, Map<String, String> query) {
        String url = buildUrl(path, query);
        ResponseEntity<String> response = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(jsonHeaders()), String.class);
        Map<String, Object> body = gson.fromJson(response.getBody(), MAP_TYPE);
        if (body == null) {
            return Collections.emptyList();
        }
        Object data = body.get("data");
        if (data == null) {
            return Collections.emptyList();
        }
        return gson.fromJson(gson.toJson(data), LIST_MAP_TYPE);
    }

    public Map<String, Object> postMap(String path, Object payload) {
        String url = buildUrl(path, Collections.emptyMap());
        HttpEntity<String> entity = new HttpEntity<>(gson.toJson(payload), jsonHeaders());
        ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);
        return unwrap(response.getBody());
    }

    private Map<String, Object> unwrap(String body) {
        if (StringUtils.isBlank(body)) {
            return Collections.emptyMap();
        }
        Map<String, Object> parsed = gson.fromJson(body, MAP_TYPE);
        if (parsed == null) {
            return Collections.emptyMap();
        }
        Object data = parsed.get("data");
        if (data instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) map;
            return cast;
        }
        return parsed;
    }

    private String buildUrl(String path, Map<String, String> query) {
        Map<String, String> mergedQuery = new HashMap<>();
        if (query != null) {
            mergedQuery.putAll(query);
        }
        if (!mergedQuery.containsKey("tenant_id")) {
            String tenantId = io.dataease.fork.context.ForkRequestContext.getTenantId();
            if (org.apache.commons.lang3.StringUtils.isNotBlank(tenantId)) {
                mergedQuery.put("tenant_id", tenantId);
            }
        }
        String base = StringUtils.removeEnd(properties.getPlatform().getUrl(), "/");
        String normalizedPath = normalizeInnerPath(path);
        StringBuilder sb = new StringBuilder(base);
        if (!normalizedPath.startsWith("/")) {
            sb.append('/');
        }
        sb.append(normalizedPath);
        if (!mergedQuery.isEmpty()) {
            sb.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : mergedQuery.entrySet()) {
                if (!first) {
                    sb.append('&');
                }
                sb.append(entry.getKey()).append('=').append(entry.getValue());
                first = false;
            }
        }
        return sb.toString();
    }

    /** 平台 Inner API 挂载在 {BASELINE_CONTEXT}/api/inner */
    private String normalizeInnerPath(String path) {
        if (path.startsWith("/inner/") && !path.startsWith("/api/inner/")) {
            return "/api" + path;
        }
        return path;
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(MediaType.parseMediaTypes("application/json"));
        return headers;
    }
}
