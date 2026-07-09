package io.dataease.fork.platform;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.fork.context.ForkRequestContext;
import io.dataease.utils.JsonUtil;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * 将 platform_ds_id 数据源在 Calcite 执行前解析为 exec-bridge 临时 JDBC 配置（凭据不落库）。
 */
@Component
public class PlatformDatasourceBridge {

    public static final String PLATFORM_DS_ID = "platformDsId";

    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {
    }.getType();

    private final PlatformJdbcBridgeClient jdbcBridgeClient;
    private final Gson gson = new Gson();

    public PlatformDatasourceBridge(PlatformJdbcBridgeClient jdbcBridgeClient) {
        this.jdbcBridgeClient = jdbcBridgeClient;
    }

    public void resolveExecBridgeConfigs(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null || dsMap.isEmpty()) {
            return;
        }
        for (DatasourceSchemaDTO ds : dsMap.values()) {
            Long platformDsId = extractPlatformDsId(ds.getConfiguration());
            if (platformDsId == null) {
                continue;
            }
            Map<String, Object> bridge = jdbcBridgeClient.getExecBridge(platformDsId, ForkRequestContext.getTenantId());
            applyBridge(ds, platformDsId, bridge);
        }
    }

    public Long extractPlatformDsId(String configuration) {
        if (StringUtils.isBlank(configuration)) {
            return null;
        }
        Map<String, Object> config = gson.fromJson(configuration, MAP_TYPE);
        if (config == null || config.get(PLATFORM_DS_ID) == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(config.get(PLATFORM_DS_ID)));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public boolean isPlatformDatasource(String configuration) {
        return extractPlatformDsId(configuration) != null;
    }

    public String mapPlatformDbTypeToCalcite(String platformDbType) {
        if (StringUtils.isBlank(platformDbType)) {
            return "mysql";
        }
        return switch (platformDbType.toLowerCase()) {
            case "mysql" -> "mysql";
            case "postgresql", "pg" -> "pg";
            case "dm" -> "oracle";
            case "kingbase" -> "pg";
            case "biaoduoduo", "topic_set" -> "duckdb";
            default -> "mysql";
        };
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

        Map<String, Object> config = new LinkedHashMap<>();
        config.put(PLATFORM_DS_ID, platformDsId);
        config.put("urlType", "jdbcUrl");
        config.put("jdbcUrl", bridge.get("jdbcUrl"));
        config.put("driver", bridge.get("driverClassName"));
        config.put("username", StringUtils.defaultString((String) bridge.get("username")));
        config.put("password", StringUtils.defaultString((String) bridge.get("password")));

        if ("duckdb".equals(calciteType)) {
            Object schema = bridge.get("duckdbSchema");
            config.put("schema", schema != null ? String.valueOf(schema) : "main");
            config.put("dataBase", config.get("schema"));
        }

        ds.setConfiguration(JsonUtil.toJSONString(config).toString());
    }

    public Map<String, Object> buildStoredConfiguration(Long platformDsId) {
        Map<String, Object> config = new HashMap<>();
        config.put(PLATFORM_DS_ID, platformDsId);
        return config;
    }
}
