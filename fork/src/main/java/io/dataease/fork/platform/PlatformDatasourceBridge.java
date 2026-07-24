package io.dataease.fork.platform;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.extensions.datasource.dto.DatasourceDTO;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.DsTypeDTO;
import io.dataease.extensions.datasource.vo.DatasourceConfiguration;
import io.dataease.fork.config.ForkProperties;
import io.dataease.utils.BeanUtils;
import io.dataease.utils.JsonUtil;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
/**
 * 平台数据源 → Calcite JDBC 的统一解析层（exec-bridge + 短 TTL 缓存）。
 * 达梦/金仓 compat 解析内聚于此（{@link Compat}），避免再拆 util 文件。
 */
@Component
public class PlatformDatasourceBridge {
    public static final String PLATFORM_DS_ID = "platformDsId";
    /** 表名 schema.table 解析出的物理 schema，applyBridge 重建配置时优先采用 */
    public static final String PREFERRED_SCHEMA = "preferredSchema";
    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();
    private static final Pattern PLATFORM_DS_ID_PATTERN = Pattern.compile(
            "\"platformDsId\"\\s*:\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private final PlatformHttpClient platformHttp;
    private final ForkProperties forkProperties;
    private final Gson gson = new Gson();
    private final ConcurrentHashMap<String, CachedBridge> bridgeCache = new ConcurrentHashMap<>();

    public PlatformDatasourceBridge(PlatformHttpClient platformHttp, ForkProperties forkProperties) {
        this.platformHttp = platformHttp;
        this.forkProperties = forkProperties;
    }

    /**
     * 将表名解析出的物理 schema 写入 dsMap.configuration，供后续 initConnection → applyBridge 使用。
     */
    public void stampPreferredSchemasOntoDsMap(
            Map<Long, DatasourceSchemaDTO> dsMap, Map<Long, String> preferredByDsId) {
        if (dsMap == null || dsMap.isEmpty() || preferredByDsId == null || preferredByDsId.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, DatasourceSchemaDTO> entry : dsMap.entrySet()) {
            String schema = preferredByDsId.get(entry.getKey());
            DatasourceSchemaDTO ds = entry.getValue();
            if (StringUtils.isBlank(schema) || ds == null) {
                continue;
            }
            Map<String, Object> config = new LinkedHashMap<>();
            try {
                Map<String, Object> existing = gson.fromJson(ds.getConfiguration(), MAP_TYPE);
                if (existing != null) {
                    config.putAll(existing);
                }
            } catch (Exception ignored) {
                // replace with preferred only
            }
            config.put(PREFERRED_SCHEMA, schema.trim());
            config.put("schema", schema.trim());
            ds.setConfiguration(JsonUtil.toJSONString(config).toString());
        }
    }
    /**
     * Calcite 执行前统一入口：解析 dsMap 中所有 platform 数据源。
     */
    public void resolveExecBridgeConfigs(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null || dsMap.isEmpty()) {
            return;
        }
        for (DatasourceSchemaDTO ds : dsMap.values()) {
            Long platformDsId = extractPlatformDsId(ds.getConfiguration());
            if (platformDsId == null) {
                continue;
            }
            try {
                Map<String, Object> bridge = getExecBridgeCached(platformDsId);
                applyBridge(ds, platformDsId, bridge);
            } catch (Exception ex) {
                throw wrapBridgeFailure(platformDsId, ex);
            }
        }
    }
    public void resolvePlatformDatasource(DatasourceDTO datasourceDTO) {
        if (datasourceDTO == null || extractPlatformDsId(datasourceDTO.getConfiguration()) == null) {
            return;
        }
        DatasourceSchemaDTO schema = new DatasourceSchemaDTO();
        BeanUtils.copyBean(schema, datasourceDTO);
        resolveExecBridgeConfigs(Map.of(schema.getId(), schema));
        datasourceDTO.setConfiguration(schema.getConfiguration());
        datasourceDTO.setType(schema.getType());
    }
    public Long extractPlatformDsId(String configuration) {
        if (StringUtils.isBlank(configuration)) {
            return null;
        }
        try {
            Map<String, Object> config = gson.fromJson(configuration, MAP_TYPE);
            if (config != null) {
                Long parsed = parsePlatformDsIdValue(config.get(PLATFORM_DS_ID));
                if (parsed != null) {
                    return parsed;
                }
            }
        } catch (Exception ignored) {
            // fall through to regex
        }
        Matcher matcher = PLATFORM_DS_ID_PATTERN.matcher(configuration);
        if (matcher.find()) {
            return Long.parseLong(matcher.group(1));
        }
        return null;
    }
    public boolean isPlatformMappedDatasource(String name, String configuration) {
        if (extractPlatformDsId(configuration) != null) {
            return true;
        }
        return StringUtils.isNotBlank(name) && name.matches("platform-\\d+");
    }
    public Long resolvePlatformDsId(String name, String configuration) {
        Long platformDsId = extractPlatformDsId(configuration);
        if (platformDsId != null) {
            return platformDsId;
        }
        if (StringUtils.isNotBlank(name) && name.startsWith("platform-")) {
            try {
                return Long.parseLong(name.substring("platform-".length()));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
    private Long parsePlatformDsIdValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
    public String mapPlatformDbTypeToCalcite(String platformDbType) {
        if (StringUtils.isBlank(platformDbType)) {
            return "mysql";
        }
        return switch (platformDbType.toLowerCase()) {
            case "mysql" -> "mysql";
            case "postgresql", "pg" -> "pg";
            // 勿映射成 oracle/pg：驱动与 JDBC URL 与 DE 白名单不一致会直接 invalid driver
            case "dm" -> "dm";
            case "kingbase" -> "kingbase";
            case "biaoduoduo", "topic_set" -> "duckdb";
            default -> "mysql";
        };
    }
    public Map<String, Object> buildStoredConfiguration(Long platformDsId) {
        Map<String, Object> config = new HashMap<>();
        config.put(PLATFORM_DS_ID, platformDsId);
        return config;
    }
    private Map<String, Object> getExecBridgeCached(Long platformDsId) {
        // 平台数据源可能挂在 guest 等任意租户；Metric 只存 platformDsId，exec-bridge 不按租户过滤。
        String cacheKey = String.valueOf(platformDsId);
        long ttlMs = Math.max(0L, forkProperties.getExecBridgeCacheTtlSeconds()) * 1000L;
        if (ttlMs > 0L) {
            CachedBridge cached = bridgeCache.get(cacheKey);
            if (cached != null && cached.expiresAtMs > System.currentTimeMillis()) {
                return cached.payload;
            }
        }
        Map<String, Object> bridge = platformHttp.getExecBridge(platformDsId, null);
        if (ttlMs > 0L && bridge != null && !bridge.isEmpty()) {
            bridgeCache.put(cacheKey, new CachedBridge(bridge, System.currentTimeMillis() + ttlMs));
        }
        return bridge;
    }
    private void applyBridge(DatasourceSchemaDTO ds, Long platformDsId, Map<String, Object> bridge) {
        if (bridge == null || bridge.isEmpty()) {
            throw new IllegalStateException("exec-bridge 返回为空, platformDsId=" + platformDsId);
        }
        Object jdbcUrl = bridge.get("jdbcUrl");
        Object driver = bridge.get("driverClassName");
        if (jdbcUrl == null || StringUtils.isBlank(String.valueOf(jdbcUrl))
                || driver == null || StringUtils.isBlank(String.valueOf(driver))) {
            throw new IllegalStateException("exec-bridge 缺少 jdbcUrl/driverClassName, platformDsId=" + platformDsId);
        }
        String platformDbType = String.valueOf(bridge.getOrDefault("dbType", "mysql"));
        String calciteType = mapPlatformDbTypeToCalcite(platformDbType);
        ds.setType(calciteType);
        String jdbcUrlText = String.valueOf(jdbcUrl);
        // DuckDB 文件由平台/Metric 共享挂载，但容器内路径不同：
        // platform 常为 /ai-platform/data/...，Metric 使用 MS_DUCKDB_PATH（默认 /app/data/...）。
        // 必须改写为本地路径，否则会出现 Cannot open file "/ai-platform/data/storage.duckdb"。
        if ("duckdb".equals(calciteType)) {
            String localPath = StringUtils.trimToEmpty(forkProperties.getDuckdbPath());
            if (StringUtils.isBlank(localPath)) {
                throw new IllegalStateException("MS_DUCKDB_PATH / fork.duckdb-path 未配置");
            }
            jdbcUrlText = localPath.startsWith("jdbc:duckdb:")
                    ? localPath
                    : "jdbc:duckdb:" + localPath.replace("\\", "/");
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put(PLATFORM_DS_ID, platformDsId);
        config.put("type", calciteType);
        config.put("dbType", platformDbType);
        config.put("urlType", "jdbcUrl");
        config.put("jdbcUrl", jdbcUrlText);
        config.put("driver", String.valueOf(driver));
        config.put("username", StringUtils.defaultString(
                bridge.get("username") == null ? null : String.valueOf(bridge.get("username"))));
        config.put("password", StringUtils.defaultString(
                bridge.get("password") == null ? null : String.valueOf(bridge.get("password"))));
        // 达梦/金仓：兼容模式影响方言与标识符引号
        if (Compat.supports(calciteType)) {
            config.put("compatMode", Compat.fromBridge(bridge, Compat.defaultFor(calciteType)));
        }
        // 懒加载连接池：避免 DE 默认 50 起步打爆平台库连接
        config.put("initialPoolSize", 1);
        config.put("minPoolSize", 1);
        config.put("maxPoolSize", 8);
        config.put("queryTimeout", 30);
        if ("duckdb".equals(calciteType)) {
            Object schema = bridge.get("duckdbSchema");
            config.put("schema", schema != null ? String.valueOf(schema) : "main");
            config.put("dataBase", config.get("schema"));
        } else {
            // 补齐 dataBase/host/port，供 JdbcSchema catalog 与 mysql/pg getJdbc 使用
            DatasourceConfiguration probe = new DatasourceConfiguration();
            probe.setUrlType("jdbcUrl");
            probe.setJdbcUrl(jdbcUrlText);
            probe.convertJdbcUrl();
            if (StringUtils.isNotBlank(probe.getDataBase())) {
                config.put("dataBase", probe.getDataBase());
            }
            if (StringUtils.isNotBlank(probe.getHost())) {
                config.put("host", probe.getHost());
            }
            if (probe.getPort() != null) {
                config.put("port", probe.getPort());
            }
            // PG/Kingbase：Calcite JdbcSchema 必须用 schema（如 public），不能用 database 名
            Object bridgeSchema = bridge.get("schema");
            String preferred = readPreferredSchema(ds.getConfiguration());
            if (StringUtils.isNotBlank(preferred)) {
                config.put("schema", preferred.trim());
                config.put(PREFERRED_SCHEMA, preferred.trim());
                jdbcUrlText = withCurrentSchema(jdbcUrlText, preferred.trim());
                config.put("jdbcUrl", jdbcUrlText);
            } else if (bridgeSchema != null && StringUtils.isNotBlank(String.valueOf(bridgeSchema))) {
                config.put("schema", String.valueOf(bridgeSchema).trim());
            } else if ("pg".equals(calciteType) || "kingbase".equals(calciteType)) {
                config.put("schema", "public");
            }
        }
        ds.setConfiguration(JsonUtil.toJSONString(config).toString());
    }

    private String readPreferredSchema(String configuration) {
        if (StringUtils.isBlank(configuration)) {
            return null;
        }
        try {
            Map<String, Object> map = gson.fromJson(configuration, MAP_TYPE);
            if (map == null || map.get(PREFERRED_SCHEMA) == null) {
                return null;
            }
            String schema = String.valueOf(map.get(PREFERRED_SCHEMA)).trim();
            return StringUtils.isNotBlank(schema) ? schema : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** 写入或替换 JDBC URL 的 currentSchema，避免金仓连接仍落在 public。 */
    private static String withCurrentSchema(String jdbcUrl, String schema) {
        if (StringUtils.isBlank(jdbcUrl) || StringUtils.isBlank(schema)) {
            return jdbcUrl;
        }
        if (jdbcUrl.matches("(?i).*[?&]currentSchema=[^&]*.*")) {
            return jdbcUrl.replaceAll("(?i)([?&]currentSchema=)[^&]*", "$1" + schema);
        }
        return jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }
    private IllegalStateException wrapBridgeFailure(Long platformDsId, Exception ex) {
        if (ex instanceof IllegalStateException illegalStateException) {
            return illegalStateException;
        }
        return new IllegalStateException("exec-bridge 解析失败, platformDsId=" + platformDsId + ": " + ex.getMessage(), ex);
    }

    private record CachedBridge(Map<String, Object> payload, long expiresAtMs) {
    }

    /**
     * 达梦 / 金仓 compatMode → 方言默认值 / 标识符引号。
     * 内聚在 Bridge，供 CalciteProvider / DatasetSQLManage / Service 共用。
     */
    public static final class Compat {
        public static final String NONE = "none";
        public static final String ORACLE = "oracle";
        public static final String MYSQL = "mysql";
        public static final String PG = "pg";
        public static final String SQLSERVER = "sqlserver";
        /** 达梦官方 COMPATIBLE_MODE 默认 0（无兼容） */
        public static final String DM_DEFAULT = NONE;
        /** 金仓 initdb 默认 Oracle；无「无兼容」 */
        public static final String KINGBASE_DEFAULT = ORACLE;

        private static final Set<String> SUPPORTED = Set.of(NONE, ORACLE, MYSQL, PG, SQLSERVER);

        private Compat() {
        }

        public static String defaultFor(String calciteType) {
            if ("kingbase".equalsIgnoreCase(calciteType)) {
                return KINGBASE_DEFAULT;
            }
            return DM_DEFAULT;
        }

        public static boolean supports(String calciteType) {
            return "dm".equalsIgnoreCase(calciteType) || "kingbase".equalsIgnoreCase(calciteType);
        }

        public static String normalize(String raw, String defaultMode) {
            String fallback = SUPPORTED.contains(defaultMode) ? defaultMode : DM_DEFAULT;
            if (StringUtils.isBlank(raw)) {
                return fallback;
            }
            String mode = raw.trim().toLowerCase();
            if ("postgresql".equals(mode) || "postgres".equals(mode) || "kingbase".equals(mode)) {
                mode = PG;
            }
            if ("sql_server".equals(mode) || "mssql".equals(mode)) {
                mode = SQLSERVER;
            }
            if ("0".equals(mode) || "native".equals(mode) || "dm".equals(mode)) {
                mode = NONE;
            }
            if (!SUPPORTED.contains(mode)) {
                return fallback;
            }
            // 金仓等不支持无兼容：none 回退到该库默认
            if (NONE.equals(mode) && !NONE.equals(fallback)) {
                return fallback;
            }
            return mode;
        }

        public static String fromConfiguration(String configurationJson, String defaultMode) {
            if (StringUtils.isBlank(configurationJson)) {
                return normalize(null, defaultMode);
            }
            try {
                Map<?, ?> config = JsonUtil.parseObject(configurationJson, Map.class);
                if (config == null) {
                    return normalize(null, defaultMode);
                }
                Object mode = config.get("compatMode");
                if (mode == null) {
                    mode = config.get("compat_mode");
                }
                return normalize(mode == null ? null : String.valueOf(mode), defaultMode);
            } catch (Exception ignored) {
                return normalize(null, defaultMode);
            }
        }

        public static String fromBridge(Map<String, Object> bridge, String defaultMode) {
            if (bridge == null || bridge.isEmpty()) {
                return normalize(null, defaultMode);
            }
            Object mode = bridge.get("compatMode");
            if (mode == null) {
                mode = bridge.get("compat_mode");
            }
            return normalize(mode == null ? null : String.valueOf(mode), defaultMode);
        }

        public static void applyQuoting(DsTypeDTO dto, String compatMode, String defaultMode) {
            if (dto == null) {
                return;
            }
            switch (normalize(compatMode, defaultMode)) {
                case MYSQL -> {
                    dto.setPrefix("`");
                    dto.setSuffix("`");
                }
                case SQLSERVER -> {
                    dto.setPrefix("[");
                    dto.setSuffix("]");
                }
                case NONE, PG, ORACLE -> {
                    dto.setPrefix("\"");
                    dto.setSuffix("\"");
                }
                default -> {
                    dto.setPrefix("\"");
                    dto.setSuffix("\"");
                }
            }
        }
    }
}
