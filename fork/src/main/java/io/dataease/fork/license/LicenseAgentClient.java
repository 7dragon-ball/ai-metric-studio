package io.dataease.fork.license;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 与 Simple-ETL {@code LicenseAgentClient} 对齐：license-agent + product=simple-etl + 日缓存。
 */
@Component
public class LicenseAgentClient {

    private static final Logger log = LoggerFactory.getLogger(LicenseAgentClient.class);
    private static final int LICENSE_VALID_CODE = 10000;

    @Value("${license.agent.url}")
    private String agentUrl;

    @Value("${license.agent.product:simple-etl}")
    private String product;

    @Value("${license.agent.cache-max-seconds:43200}")
    private long cacheMaxSeconds;

    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public boolean isLicensed() {
        String key = dailyCacheKey();
        long nowEpoch = System.currentTimeMillis() / 1000;
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAtMs > System.currentTimeMillis()) {
            if (cached.licenseExpiredEpoch != null && nowEpoch >= cached.licenseExpiredEpoch) {
                cache.remove(key);
                return false;
            }
            return true;
        }
        ValidationResult result = validateFromAgent();
        if (result.valid) {
            long ttlMs = Math.min(cacheMaxSeconds * 1000L, millisUntilEndOfDay());
            cache.put(key, new CacheEntry(result.licenseExpiredEpoch, System.currentTimeMillis() + ttlMs));
        } else {
            cache.remove(key);
        }
        return result.valid;
    }

    private ValidationResult validateFromAgent() {
        HttpURLConnection conn = null;
        try {
            String base = agentUrl.endsWith("/") ? agentUrl.substring(0, agentUrl.length() - 1) : agentUrl;
            URL url = new URL(base + "/validate?product=" + product);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(10000);
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(new byte[0]);
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (stream == null) {
                log.warn("license agent validate empty response, status={}", status);
                return ValidationResult.invalid();
            }
            String body = readStream(stream);
            JsonObject resp = JsonParser.parseString(body).getAsJsonObject();
            if (resp == null) {
                return ValidationResult.invalid();
            }
            Integer code = resp.has("code") && !resp.get("code").isJsonNull()
                    ? resp.get("code").getAsInt()
                    : null;
            Long expiredEpoch = null;
            if (resp.has("data") && resp.get("data").isJsonObject()) {
                JsonObject data = resp.getAsJsonObject("data");
                if (data.has("expired_date") && !data.get("expired_date").isJsonNull()) {
                    expiredEpoch = data.get("expired_date").getAsLong();
                }
            }
            if (code != null && code == LICENSE_VALID_CODE) {
                if (expiredEpoch != null && System.currentTimeMillis() / 1000 >= expiredEpoch) {
                    return new ValidationResult(false, expiredEpoch);
                }
                return new ValidationResult(true, expiredEpoch);
            }
            log.info("license agent validate not valid, code={}, body={}", code, body);
            return new ValidationResult(false, expiredEpoch);
        } catch (Exception e) {
            log.warn("license agent validate failed: {}", e.toString());
            return ValidationResult.invalid();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readStream(InputStream stream) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private String dailyCacheKey() {
        return product + ":" + LocalDate.now(ZoneId.systemDefault());
    }

    private long millisUntilEndOfDay() {
        long startOfTomorrow = LocalDate.now(ZoneId.systemDefault())
                .plusDays(1)
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();
        return Math.max(60_000L, startOfTomorrow - System.currentTimeMillis());
    }

    private static final class CacheEntry {
        private final Long licenseExpiredEpoch;
        private final long expiresAtMs;

        private CacheEntry(Long licenseExpiredEpoch, long expiresAtMs) {
            this.licenseExpiredEpoch = licenseExpiredEpoch;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class ValidationResult {
        private final boolean valid;
        private final Long licenseExpiredEpoch;

        private ValidationResult(boolean valid, Long licenseExpiredEpoch) {
            this.valid = valid;
            this.licenseExpiredEpoch = licenseExpiredEpoch;
        }

        private static ValidationResult invalid() {
            return new ValidationResult(false, null);
        }
    }
}
