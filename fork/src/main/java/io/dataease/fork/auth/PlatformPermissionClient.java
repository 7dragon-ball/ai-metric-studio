package io.dataease.fork.auth;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.platform.PlatformHttpClients;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
public class PlatformPermissionClient {

    private static final Logger log = LoggerFactory.getLogger(PlatformPermissionClient.class);
    private static final String PERMISSION_KEY = "metric-studio";

    private final ForkProperties properties;
    private final RestTemplate restTemplate;
    private final Gson gson = new Gson();
    private final Map<String, CachedPermission> cache = new ConcurrentHashMap<>();

    public PlatformPermissionClient(ForkProperties properties) {
        this.properties = properties;
        this.restTemplate = PlatformHttpClients.newRestTemplate();
    }

    public PermissionData getPermission(String username) {
        if (StringUtils.isBlank(username)) {
            return PermissionData.EMPTY;
        }
        long now = System.currentTimeMillis();
        CachedPermission cached = cache.get(username);
        if (cached != null && cached.expiresAt > now) {
            return cached.data;
        }
        PermissionData loaded = loadPermission(username);
        cache.put(username, new CachedPermission(loaded, now + 60_000L));
        return loaded;
    }

    private PermissionData loadPermission(String username) {
        try {
            String base = StringUtils.removeEnd(properties.getPlatform().getUrl(), "/");
            String url = base + "/api/inner/permission/data?username="
                    + URLEncoder.encode(username, StandardCharsets.UTF_8)
                    + "&key=" + PERMISSION_KEY;
            HttpHeaders headers = new HttpHeaders();
            headers.setAccept(MediaType.parseMediaTypes("application/json"));
            ResponseEntity<String> entity = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            if (!entity.getStatusCode().is2xxSuccessful() || entity.getBody() == null) {
                return PermissionData.EMPTY;
            }
            JsonObject body = gson.fromJson(entity.getBody(), JsonObject.class);
            if (body == null || !isSuccess(body)) {
                log.warn("metric-studio permission invalid response for user={}", username);
                return PermissionData.EMPTY;
            }
            JsonObject data = body.has("data") && body.get("data").isJsonObject()
                    ? body.getAsJsonObject("data")
                    : body;
            boolean isAll = data.has("is_all") && data.get("is_all").getAsBoolean();
            if (!data.has("is_all") && data.has("isAll")) {
                isAll = data.get("isAll").getAsBoolean();
            }
            Set<String> source = parseStringSet(data.get("source"));
            Set<String> resource = parseStringSet(data.get("resource"));
            log.info(
                    "metric-studio data permission loaded: user={}, isAll={}, source={}, resource={}",
                    username,
                    isAll,
                    source.size(),
                    resource.size());
            return new PermissionData(isAll, source, resource);
        } catch (RestClientException ex) {
            log.error("load metric-studio permission failed for user={}", username, ex);
            return PermissionData.EMPTY;
        }
    }

    private boolean isSuccess(JsonObject body) {
        if (!body.has("code")) {
            return true;
        }
        int code = body.get("code").getAsInt();
        return code == 0 || code == 200;
    }

    private Set<String> parseStringSet(JsonElement element) {
        if (element == null || !element.isJsonArray()) {
            return Collections.emptySet();
        }
        JsonArray array = element.getAsJsonArray();
        Set<String> result = new HashSet<>();
        for (JsonElement item : array) {
            if (item != null && !item.isJsonNull()) {
                result.add(item.getAsString());
            }
        }
        return result;
    }

    public static class PermissionData {
        public static final PermissionData EMPTY =
                new PermissionData(false, Collections.emptySet(), Collections.emptySet());

        public final boolean isAll;
        public final Set<String> source;
        public final Set<String> resource;

        PermissionData(boolean isAll, Set<String> source, Set<String> resource) {
            this.isAll = isAll;
            this.source = Collections.unmodifiableSet(new HashSet<>(source));
            this.resource = Collections.unmodifiableSet(new HashSet<>(resource));
        }
    }

    private static final class CachedPermission {
        private final PermissionData data;
        private final long expiresAt;

        private CachedPermission(PermissionData data, long expiresAt) {
            this.data = data;
            this.expiresAt = expiresAt;
        }
    }
}
