package io.dataease.fork.platform;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.auth.ForkInnerAuth;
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
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class PlatformHttpClient {

    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int READ_TIMEOUT_MS = 10_000;

    private final ForkProperties properties;
    private final RestTemplate restTemplate;
    private final Gson gson = new Gson();

    public PlatformHttpClient(ForkProperties properties) {
        this.properties = properties;
        this.restTemplate = newRestTemplate();
    }

    public static RestTemplate newRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        return new RestTemplate(factory);
    }

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();
    private static final Type LIST_MAP_TYPE = new TypeToken<List<Map<String, Object>>>() {
    }.getType();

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
        Map<String, Object> body = parseBody(response.getBody());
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
        Map<String, Object> parsed = parseBody(body);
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

    private Map<String, Object> parseBody(String body) {
        if (StringUtils.isBlank(body)) {
            return null;
        }
        Map<String, Object> parsed = gson.fromJson(body, MAP_TYPE);
        if (parsed == null) {
            return null;
        }
        assertPlatformSuccess(parsed);
        return parsed;
    }

    private void assertPlatformSuccess(Map<String, Object> body) {
        if (!body.containsKey("code")) {
            return;
        }
        Object codeObj = body.get("code");
        if (codeObj == null) {
            return;
        }
        int code;
        try {
            // Gson 解析 JSON 数字为 Double，404 会变成 "404.0"，不能用 isNumeric 判断。
            code = (int) Math.round(Double.parseDouble(String.valueOf(codeObj)));
        } catch (NumberFormatException ex) {
            return;
        }
        if (code == 0 || code == 200) {
            return;
        }
        String message = String.valueOf(body.getOrDefault("message", "platform api failed"));
        throw new IllegalStateException("Platform API error (code=" + code + "): " + message);
    }

    private String buildUrl(String path, Map<String, String> query) {
        Map<String, String> mergedQuery = new HashMap<>();
        if (query != null) {
            mergedQuery.putAll(query);
        }
        String base = StringUtils.removeEnd(properties.getPlatform().getUrl(), "/");
        String normalizedPath = normalizeInnerPath(path);
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(base).path(normalizedPath);
        mergedQuery.forEach(builder::queryParam);
        return builder.build().encode().toUriString();
    }

    /** 平台 Inner API 挂载在 {BASELINE_CONTEXT}/api/inner */
    private String normalizeInnerPath(String path) {
        if (path.startsWith("/inner/") && !path.startsWith("/api/inner/")) {
            return "/api" + path;
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(MediaType.parseMediaTypes("application/json"));
        headers.set(ForkInnerAuth.INNER_SECRET_HEADER, ForkInnerAuth.INNER_SECRET);
        return headers;
    }
}
