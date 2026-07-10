package io.dataease.fork.platform;



import com.google.gson.Gson;

import com.google.gson.reflect.TypeToken;

import io.dataease.extensions.datasource.dto.DatasourceDTO;

import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;

import io.dataease.fork.config.ForkProperties;

import io.dataease.fork.context.ForkRequestContext;

import io.dataease.utils.BeanUtils;

import io.dataease.utils.JsonUtil;

import io.dataease.utils.LogUtil;

import java.lang.reflect.Type;

import java.util.ArrayList;

import java.util.HashMap;

import java.util.Iterator;

import java.util.LinkedHashMap;

import java.util.List;

import java.util.Map;

import java.util.concurrent.ConcurrentHashMap;

import java.util.regex.Matcher;

import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import org.springframework.stereotype.Component;



/**

 * 平台数据源 → Calcite JDBC 的统一解析层（exec-bridge + 短 TTL 缓存）。

 */

@Component

public class PlatformDatasourceBridge {



    public static final String PLATFORM_DS_ID = "platformDsId";



    public enum BridgeResolveMode {

        /** 预览/发布/同步：bridge 失败直接抛错 */

        STRICT,

        /** 启动预热：bridge 失败跳过该数据源并告警 */

        WARMUP

    }



    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {

    }.getType();

    private static final Pattern PLATFORM_DS_ID_PATTERN = Pattern.compile(
            "\"platformDsId\"\\s*:\\s*(\\d+)", Pattern.CASE_INSENSITIVE);



    private final PlatformJdbcBridgeClient jdbcBridgeClient;

    private final ForkProperties forkProperties;

    private final Gson gson = new Gson();

    private final ConcurrentHashMap<String, CachedBridge> bridgeCache = new ConcurrentHashMap<>();



    public PlatformDatasourceBridge(PlatformJdbcBridgeClient jdbcBridgeClient, ForkProperties forkProperties) {

        this.jdbcBridgeClient = jdbcBridgeClient;

        this.forkProperties = forkProperties;

    }



    /**

     * Calcite 执行前统一入口：解析 dsMap 中所有 platform 数据源。

     */

    public void resolveExecBridgeConfigs(Map<Long, DatasourceSchemaDTO> dsMap) {

        resolveExecBridgeConfigs(dsMap, BridgeResolveMode.STRICT);

    }



    public void resolveExecBridgeConfigs(Map<Long, DatasourceSchemaDTO> dsMap, BridgeResolveMode mode) {

        if (dsMap == null || dsMap.isEmpty()) {

            return;

        }

        List<Long> failedIds = new ArrayList<>();

        for (DatasourceSchemaDTO ds : dsMap.values()) {

            Long platformDsId = extractPlatformDsId(ds.getConfiguration());

            if (platformDsId == null) {

                continue;

            }

            try {

                Map<String, Object> bridge = getExecBridgeCached(platformDsId);

                applyBridge(ds, platformDsId, bridge);

            } catch (Exception ex) {

                if (mode == BridgeResolveMode.WARMUP) {

                    failedIds.add(ds.getId());

                    LogUtil.warn("Skip platform datasource warmup [" + ds.getName() + "], platformDsId="

                            + platformDsId + ": " + ex.getMessage());

                } else {

                    throw wrapBridgeFailure(platformDsId, ex);

                }

            }

        }

        if (mode == BridgeResolveMode.WARMUP && !failedIds.isEmpty()) {

            Iterator<Map.Entry<Long, DatasourceSchemaDTO>> iterator = dsMap.entrySet().iterator();

            while (iterator.hasNext()) {

                if (failedIds.contains(iterator.next().getKey())) {

                    iterator.remove();

                }

            }

        }

    }



    /**

     * 启动预热：platform 源 bridge 失败时返回 false，调用方应跳过 initConnection。

     */

    public boolean tryResolveExecBridgeConfigs(Map<Long, DatasourceSchemaDTO> dsMap) {

        if (dsMap == null || dsMap.isEmpty()) {

            return false;

        }

        boolean hasPlatformDatasource = dsMap.values().stream()

                .anyMatch(ds -> extractPlatformDsId(ds.getConfiguration()) != null);

        if (!hasPlatformDatasource) {

            return true;

        }

        resolveExecBridgeConfigs(dsMap, BridgeResolveMode.WARMUP);

        return !dsMap.isEmpty();

    }



    public void resolvePlatformDatasource(DatasourceDTO datasourceDTO) {

        if (datasourceDTO == null || !isPlatformDatasource(datasourceDTO.getConfiguration())) {

            return;

        }

        DatasourceSchemaDTO schema = new DatasourceSchemaDTO();

        BeanUtils.copyBean(schema, datasourceDTO);

        resolveExecBridgeConfigs(Map.of(schema.getId(), schema), BridgeResolveMode.STRICT);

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



    public boolean isPlatformDatasource(String configuration) {

        return extractPlatformDsId(configuration) != null;

    }



    public boolean isPlatformMappedDatasource(String name, String configuration) {

        if (extractPlatformDsId(configuration) != null) {

            return true;

        }

        return StringUtils.isNotBlank(name) && name.matches("platform-\\d+");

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

            case "dm" -> "oracle";

            case "kingbase" -> "pg";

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

        String tenantId = resolveTenantId();

        String cacheKey = platformDsId + ":" + tenantId;

        long ttlMs = Math.max(0L, forkProperties.getExecBridgeCacheTtlSeconds()) * 1000L;

        if (ttlMs > 0L) {

            CachedBridge cached = bridgeCache.get(cacheKey);

            if (cached != null && cached.expiresAtMs > System.currentTimeMillis()) {

                return cached.payload;

            }

        }

        Map<String, Object> bridge = jdbcBridgeClient.getExecBridge(platformDsId, tenantId);

        if (ttlMs > 0L && bridge != null && !bridge.isEmpty()) {

            bridgeCache.put(cacheKey, new CachedBridge(bridge, System.currentTimeMillis() + ttlMs));

        }

        return bridge;

    }



    private String resolveTenantId() {

        String tenantId = ForkRequestContext.getTenantId();

        if (StringUtils.isNotBlank(tenantId)) {

            return tenantId;

        }

        return StringUtils.defaultIfBlank(forkProperties.getDefaultTenantId(), "1");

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



    private IllegalStateException wrapBridgeFailure(Long platformDsId, Exception ex) {

        if (ex instanceof IllegalStateException illegalStateException) {

            return illegalStateException;

        }

        return new IllegalStateException("exec-bridge 解析失败, platformDsId=" + platformDsId + ": " + ex.getMessage(), ex);

    }



    private record CachedBridge(Map<String, Object> payload, long expiresAtMs) {

    }

}


