package io.dataease.fork.platform;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.fork.auth.ForkInnerAuth;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.context.ForkRequestContext;
import java.lang.reflect.Type;
import java.net.URI;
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

/**
 * 平台 Inner API 统一 HTTP 客户端（exec-bridge / 元数据 / 主题集）。
 */
@Component
public class PlatformHttpClient {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    /** register / sync-done 会触发平台侧 schema 工作，10s 易超时被 HtmlResourceFilter 打成 400 */
    private static final int READ_TIMEOUT_MS = 60_000;
    /** 物化 append/upsert 可能携带较大 JSON 页，单独放宽 */
    private static final int MATERIALIZE_READ_TIMEOUT_MS = 300_000;

    private final ForkProperties properties;
    private final RestTemplate restTemplate;
    private final RestTemplate materializeRestTemplate;
    private final Gson gson = new Gson();

    public PlatformHttpClient(ForkProperties properties) {
        this.properties = properties;
        this.restTemplate = newRestTemplate();
        this.materializeRestTemplate = newMaterializeRestTemplate();
    }

    public static RestTemplate newRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        return new RestTemplate(factory);
    }

    public static RestTemplate newMaterializeRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(MATERIALIZE_READ_TIMEOUT_MS);
        return new RestTemplate(factory);
    }

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();
    private static final Type LIST_MAP_TYPE = new TypeToken<List<Map<String, Object>>>() {
    }.getType();

    public Map<String, Object> getMap(String path, Map<String, String> query) {
        return unwrap(exchange(buildUri(path, query), HttpMethod.GET, null));
    }

    public List<Map<String, Object>> getList(String path, Map<String, String> query) {
        Map<String, Object> body = parseBody(exchange(buildUri(path, query), HttpMethod.GET, null));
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
        return unwrap(exchange(buildUri(path, Collections.emptyMap()), HttpMethod.POST, payload));
    }

    public Map<String, Object> postMaterializeMap(String path, Object payload) {
        return unwrap(exchangeMaterialize(buildUri(path, Collections.emptyMap()), HttpMethod.POST, payload));
    }

    private String exchange(URI uri, HttpMethod method, Object payload) {
        return doExchange(restTemplate, uri, method, payload);
    }

    private String exchangeMaterialize(URI uri, HttpMethod method, Object payload) {
        return doExchange(materializeRestTemplate, uri, method, payload);
    }

    private String doExchange(RestTemplate client, URI uri, HttpMethod method, Object payload) {
        try {
            HttpEntity<?> entity = payload == null
                    ? new HttpEntity<>(jsonHeaders())
                    : new HttpEntity<>(gson.toJson(payload), jsonHeaders());
            // 必须传 URI：若传已 encode 的 String，RestTemplate 可能对中文 query 二次编码
            ResponseEntity<String> response = client.exchange(uri, method, entity, String.class);
            return response.getBody();
        } catch (org.springframework.web.client.RestClientResponseException ex) {
            String remoteMsg = extractPlatformMessage(ex.getResponseBodyAsString());
            throw new IllegalStateException(
                    "Platform API HTTP " + ex.getStatusCode().value() + ": "
                            + (remoteMsg != null ? remoteMsg : ex.getStatusText()),
                    ex);
        } catch (org.springframework.web.client.RestClientException ex) {
            throw new IllegalStateException("Platform API unreachable: " + ex.getMessage(), ex);
        }
    }

    private String extractPlatformMessage(String body) {
        if (StringUtils.isBlank(body)) {
            return null;
        }
        try {
            Map<String, Object> parsed = gson.fromJson(body, MAP_TYPE);
            if (parsed == null) {
                return null;
            }
            Object message = parsed.get("message");
            if (message == null) {
                message = parsed.get("msg");
            }
            return message != null ? String.valueOf(message) : null;
        } catch (Exception ignored) {
            return body.length() > 200 ? body.substring(0, 200) : body;
        }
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
        String message = String.valueOf(
                body.getOrDefault("message", body.getOrDefault("msg", "platform api failed")));
        throw new IllegalStateException("Platform API error (code=" + code + "): " + message);
    }

    private URI buildUri(String path, Map<String, String> query) {
        Map<String, String> mergedQuery = new HashMap<>();
        if (query != null) {
            mergedQuery.putAll(query);
        }
        String base = StringUtils.removeEnd(properties.getPlatform().getUrl(), "/");
        String normalizedPath = normalizeInnerPath(path);
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(base).path(normalizedPath);
        mergedQuery.forEach(builder::queryParam);
        return builder.build().encode().toUri();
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

    // --- exec-bridge ---

    /** {@code tenantId} 为 null 时不按平台租户过滤（Metric bind 只存 platformDsId）。 */
    public Map<String, Object> getExecBridge(Long datasourceId, String tenantId) {
        Map<String, String> query = new HashMap<>();
        if (tenantId != null) {
            query.put("tenant_id", tenantId);
        }
        return getMap("/inner/db_config/" + datasourceId + "/exec-bridge", query);
    }

    // --- 数据源元数据 ---

    public List<Map<String, Object>> listTables(Long datasourceId, String tableName) {
        Map<String, String> query = new HashMap<>();
        if (StringUtils.isNotBlank(tableName)) {
            query.put("tableName", tableName);
        }
        return getList("/inner/db_config/" + datasourceId + "/ds/tables", query);
    }

    public List<Map<String, Object>> listColumns(Long datasourceId, String tableName) {
        Map<String, String> query = new HashMap<>();
        query.put("tableName", tableName);
        return getList("/inner/db_config/" + datasourceId + "/ds/columns", query);
    }

    /**
     * 表多多/主题库 SQL 由平台执行（平台独占 DuckDB，Metric 不 JDBC 打开共享文件）。
     * 返回形如 { data: [ {col: val}, ... ], rows_affected: n }。
     */
    public Map<String, Object> executeOfflineQuery(Long datasourceId, String sql) {
        Map<String, Object> body = new HashMap<>();
        body.put("sql", sql);
        return postMap("/inner/db_config/" + datasourceId + "/ds/query", body);
    }

    public void checkDatasourceHealth(Long datasourceId) {
        getMap("/inner/db_config/" + datasourceId + "/ds/health", new HashMap<>());
    }

    // --- 主题集 ---

    public Map<String, Object> registerTopicSet(
            String datasetId,
            Long topicSetId,
            String tableName,
            List<Map<String, Object>> fields,
            String duckdbSchema,
            String displayName,
            String description) {
        Map<String, Object> body = new HashMap<>();
        body.put("dataset_id", datasetId);
        body.put("topic_set_id", topicSetId);
        body.put("table_name", tableName);
        body.put("fields", fields);
        body.put("duckdb_schema", duckdbSchema);
        body.put("display_name", displayName);
        body.put("description", description);
        // 仅创建默认主题库时平台会用到常量租户；绑定已有 topic_set_id 不按租户过滤
        body.put("tenant_id", ForkRequestContext.getTenantId());
        body.put("creator", ForkRequestContext.getUsername() != null ? ForkRequestContext.getUsername() : "system");
        return postMap("/inner/metric-studio/topic-set/register", body);
    }

    public Map<String, Object> unregisterTopicSet(String datasetId) {
        Map<String, Object> body = new HashMap<>();
        body.put("dataset_id", datasetId);
        return postMap("/inner/metric-studio/topic-set/unregister", body);
    }

    public Map<String, Object> topicSetSyncDone(Long topicSetDsId, String tableName, Long rowCount, String error) {
        Map<String, Object> body = new HashMap<>();
        body.put("topic_set_ds_id", topicSetDsId);
        body.put("table_name", tableName);
        body.put("row_count", rowCount);
        body.put("error", error);
        return postMap("/inner/metric-studio/topic-set/sync-done", body);
    }

    public List<Map<String, Object>> listTopicSets() {
        return getList("/inner/metric-studio/topic-set/list", new HashMap<>());
    }

    // --- DuckDB 物化（平台独占写锁） ---

    public Map<String, Object> materializeBegin(
            String duckdbSchema, String tableName, List<Map<String, Object>> columns) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("table_name", tableName);
        body.put("columns", columns);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/begin", body);
    }

    public Map<String, Object> materializeAppend(
            String duckdbSchema, String stagingTable, List<String> columns, List<Map<String, Object>> rows) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("staging_table", stagingTable);
        body.put("columns", columns);
        body.put("rows", rows);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/append", body);
    }

    public Map<String, Object> materializePromote(String duckdbSchema, String tableName, String stagingTable) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("table_name", tableName);
        body.put("staging_table", stagingTable);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/promote", body);
    }

    public Map<String, Object> materializeAbort(String duckdbSchema, String stagingTable) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("staging_table", stagingTable);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/abort", body);
    }

    public Map<String, Object> materializeUpsert(
            String duckdbSchema,
            String tableName,
            List<Map<String, Object>> columns,
            List<String> pkColumns,
            List<Map<String, Object>> rows) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("table_name", tableName);
        body.put("columns", columns);
        body.put("pk_columns", pkColumns);
        body.put("rows", rows);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/upsert", body);
    }

    public Map<String, Object> materializeEnsureTable(
            String duckdbSchema, String tableName, List<Map<String, Object>> columns) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("table_name", tableName);
        body.put("columns", columns);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/ensure-table", body);
    }

    public Map<String, Object> materializeDropTable(String duckdbSchema, String tableName) {
        Map<String, Object> body = new HashMap<>();
        body.put("duckdb_schema", duckdbSchema);
        body.put("table_name", tableName);
        return postMaterializeMap("/inner/metric-studio/topic-set/materialize/drop-table", body);
    }
}
