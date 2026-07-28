package io.dataease.fork.platform;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.dataease.api.dataset.union.UnionDTO;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.dao.auto.mapper.CoreDatasourceMapper;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.utils.IDUtils;
import io.dataease.utils.JsonUtil;
import io.dataease.utils.LogUtil;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

@Service
public class PlatformDatasourceService {

    private final CoreDatasourceMapper coreDatasourceMapper;
    private final PlatformHttpClient platformHttp;
    private final PlatformDatasourceBridge platformBridge;

    public PlatformDatasourceService(
            CoreDatasourceMapper coreDatasourceMapper,
            PlatformHttpClient platformHttp,
            PlatformDatasourceBridge platformBridge) {
        this.coreDatasourceMapper = coreDatasourceMapper;
        this.platformHttp = platformHttp;
        this.platformBridge = platformBridge;
    }

    public Map<String, Object> bindPlatformDatasource(Long platformDsId, String displayName) {
        if (platformDsId == null) {
            DEException.throwException("platformDsId 不能为空");
        }

        CoreDatasource existing = findByPlatformDsId(platformDsId);
        if (existing != null) {
            // 历史 Error 可能是瞬时超时残留；平台已恢复时需刷回 Success，否则预览永久「数据源无效」
            recoverStatusIfNeeded(existing);
            Map<String, Object> result = new HashMap<>();
            result.put("id", String.valueOf(existing.getId()));
            result.put("platformDsId", platformDsId);
            result.put("name", existing.getName());
            result.put("type", existing.getType());
            return result;
        }

        Map<String, Object> bridge = platformHttp.getExecBridge(platformDsId, null);
        String calciteType = platformBridge.mapPlatformDbTypeToCalcite(String.valueOf(bridge.get("dbType")));

        Map<String, Object> stored = new LinkedHashMap<>(platformBridge.buildStoredConfiguration(platformDsId));
        if (PlatformDatasourceBridge.Compat.supports(calciteType)) {
            stored.put(
                    "compatMode",
                    PlatformDatasourceBridge.Compat.fromBridge(
                            bridge, PlatformDatasourceBridge.Compat.defaultFor(calciteType)));
        }

        CoreDatasource datasource = new CoreDatasource();
        datasource.setId(IDUtils.snowID());
        datasource.setPid(0L);
        datasource.setName(StringUtils.defaultIfBlank(displayName, "platform-" + platformDsId));
        datasource.setType(calciteType);
        datasource.setConfiguration(JsonUtil.toJSONString(stored).toString());
        long now = System.currentTimeMillis();
        datasource.setCreateTime(now);
        datasource.setUpdateTime(now);
        datasource.setCreateBy(StringUtils.defaultIfBlank(io.dataease.fork.context.ForkRequestContext.getUsername(), "system"));
        datasource.setStatus("Success");
        coreDatasourceMapper.insert(datasource);

        Map<String, Object> result = new HashMap<>();
        result.put("id", String.valueOf(datasource.getId()));
        result.put("platformDsId", platformDsId);
        result.put("name", datasource.getName());
        result.put("type", datasource.getType());
        return result;
    }

    /** 编辑回填：fork core_datasource.id → platformDsId（configuration / name） */
    public Map<String, Object> resolveByForkId(Long forkDsId) {
        if (forkDsId == null) {
            DEException.throwException("forkDsId 不能为空");
        }
        CoreDatasource datasource = coreDatasourceMapper.selectById(forkDsId);
        if (datasource == null) {
            DEException.throwException("数据源不存在");
        }
        Long platformDsId = platformBridge.resolvePlatformDsId(datasource.getName(), datasource.getConfiguration());
        Map<String, Object> result = new HashMap<>();
        result.put("id", String.valueOf(datasource.getId()));
        result.put("platformDsId", platformDsId);
        result.put("name", datasource.getName());
        result.put("type", datasource.getType());
        return result;
    }

    public List<Map<String, Object>> listTables(Long platformDsId, String tableName) {
        return platformHttp.listTables(platformDsId, tableName);
    }

    public List<Map<String, Object>> listColumns(Long platformDsId, String tableName) {
        return platformHttp.listColumns(platformDsId, tableName);
    }

    /**
     * 预览/字段拉取前：对 union 内平台映射且 status=Error 的源向平台重检，可达则刷回 Success。
     */
    public void recoverErrorStatusesForUnion(List<UnionDTO> unions) {
        Set<Long> forkDsIds = new HashSet<>();
        collectDatasourceIds(unions, forkDsIds);
        for (Long forkDsId : forkDsIds) {
            if (forkDsId == null) {
                continue;
            }
            CoreDatasource datasource = coreDatasourceMapper.selectById(forkDsId);
            recoverStatusIfNeeded(datasource);
        }
    }

    /**
     * 预览前按 exec-bridge 校正 core_datasource.type / compatMode
     *（历史误映射或平台改达梦兼容模式后，须在拼 SQL 前落库，否则标识符引号错误）。
     */
    public void alignTypesFromExecBridgeForUnion(List<UnionDTO> unions) {
        Set<Long> forkDsIds = new HashSet<>();
        collectDatasourceIds(unions, forkDsIds);
        for (Long forkDsId : forkDsIds) {
            if (forkDsId == null) {
                continue;
            }
            CoreDatasource datasource = coreDatasourceMapper.selectById(forkDsId);
            if (datasource == null
                    || !platformBridge.isPlatformMappedDatasource(datasource.getName(), datasource.getConfiguration())) {
                continue;
            }
            Long platformDsId = platformBridge.resolvePlatformDsId(datasource.getName(), datasource.getConfiguration());
            if (platformDsId == null) {
                continue;
            }
            try {
                Map<String, Object> bridge = platformHttp.getExecBridge(platformDsId, null);
                if (bridge == null || bridge.isEmpty()) {
                    continue;
                }
                String expected = platformBridge.mapPlatformDbTypeToCalcite(
                        String.valueOf(bridge.getOrDefault("dbType", "mysql")));
                if (StringUtils.isBlank(expected)) {
                    continue;
                }
                String expectedCompat = null;
                if (PlatformDatasourceBridge.Compat.supports(expected)) {
                    String defaultMode = PlatformDatasourceBridge.Compat.defaultFor(expected);
                    expectedCompat = PlatformDatasourceBridge.Compat.fromBridge(bridge, defaultMode);
                }
                boolean typeChanged = !StringUtils.equalsIgnoreCase(expected, datasource.getType());
                boolean compatChanged = false;
                Map<String, Object> stored = parseStoredConfiguration(datasource.getConfiguration(), platformDsId);
                if (expectedCompat != null) {
                    String defaultMode = PlatformDatasourceBridge.Compat.defaultFor(expected);
                    String currentCompat = PlatformDatasourceBridge.Compat.fromConfiguration(
                            datasource.getConfiguration(), defaultMode);
                    compatChanged = !StringUtils.equals(expectedCompat, currentCompat)
                            || !stored.containsKey("compatMode");
                    stored.put("compatMode", expectedCompat);
                }
                if (!typeChanged && !compatChanged) {
                    continue;
                }
                LogUtil.info(String.format(
                        "Align platform datasource type/compat %s→%s compat=%s, forkDsId=%s, platformDsId=%s",
                        datasource.getType(),
                        expected,
                        expectedCompat,
                        datasource.getId(),
                        platformDsId));
                long now = System.currentTimeMillis();
                UpdateWrapper<CoreDatasource> updateWrapper = new UpdateWrapper<>();
                updateWrapper.eq("id", datasource.getId());
                if (typeChanged) {
                    datasource.setType(expected);
                    updateWrapper.set("type", expected);
                }
                if (typeChanged || compatChanged) {
                    String configuration = JsonUtil.toJSONString(stored).toString();
                    datasource.setConfiguration(configuration);
                    updateWrapper.set("configuration", configuration);
                }
                updateWrapper.set("update_time", now);
                datasource.setUpdateTime(now);
                coreDatasourceMapper.update(null, updateWrapper);
            } catch (Exception ex) {
                LogUtil.warn(String.format(
                        "Skip type align for forkDsId=%s: %s", datasource.getId(), ex.getMessage()));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseStoredConfiguration(String configurationJson, Long platformDsId) {
        Map<String, Object> stored = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(configurationJson)) {
            try {
                Map<?, ?> parsed = JsonUtil.parseObject(configurationJson, Map.class);
                if (parsed != null) {
                    for (Map.Entry<?, ?> entry : parsed.entrySet()) {
                        if (entry.getKey() != null) {
                            stored.put(String.valueOf(entry.getKey()), entry.getValue());
                        }
                    }
                }
            } catch (Exception ignored) {
                // fall through to rebuild minimal stored config
            }
        }
        if (!stored.containsKey(PlatformDatasourceBridge.PLATFORM_DS_ID) && platformDsId != null) {
            stored.putAll(platformBridge.buildStoredConfiguration(platformDsId));
        }
        return stored;
    }

    /**
     * 平台映射源 status=Error 时向平台 health 重检；成功则落库 Success 并更新内存对象。
     *
     * @return true 表示当前可用（本就非 Error，或已恢复为 Success）
     */
    public boolean recoverStatusIfNeeded(CoreDatasource datasource) {
        if (datasource == null) {
            return false;
        }
        if (!StringUtils.equalsIgnoreCase(datasource.getStatus(), "Error")) {
            return true;
        }
        if (!platformBridge.isPlatformMappedDatasource(datasource.getName(), datasource.getConfiguration())) {
            return false;
        }
        Long platformDsId = platformBridge.resolvePlatformDsId(datasource.getName(), datasource.getConfiguration());
        if (platformDsId == null) {
            return false;
        }
        try {
            platformHttp.checkDatasourceHealth(platformDsId);
        } catch (Exception ex) {
            LogUtil.warn(String.format(
                    "Platform datasource still Error after health check, forkDsId=%s, platformDsId=%s: %s",
                    datasource.getId(),
                    platformDsId,
                    ex.getMessage()));
            return false;
        }
        datasource.setStatus("Success");
        datasource.setUpdateTime(System.currentTimeMillis());
        UpdateWrapper<CoreDatasource> updateWrapper = new UpdateWrapper<>();
        updateWrapper.eq("id", datasource.getId());
        updateWrapper.set("status", "Success");
        updateWrapper.set("update_time", datasource.getUpdateTime());
        coreDatasourceMapper.update(null, updateWrapper);
        LogUtil.info(String.format(
                "Recovered platform datasource status Error→Success, forkDsId=%s, platformDsId=%s",
                datasource.getId(),
                platformDsId));
        return true;
    }

    private void collectDatasourceIds(List<UnionDTO> unions, Set<Long> ids) {
        if (unions == null || unions.isEmpty()) {
            return;
        }
        for (UnionDTO union : unions) {
            if (union == null) {
                continue;
            }
            DatasetTableDTO current = union.getCurrentDs();
            if (current != null && current.getDatasourceId() != null) {
                ids.add(current.getDatasourceId());
            }
            collectDatasourceIds(union.getChildrenDs(), ids);
        }
    }

    /**
     * 单源模式却关联了多个 fork 数据源时提前失败，避免按单库方言执行后甩出难懂的 SQL 语法错误。
     */
    public void guardSingleSourceMode(Boolean isCross, List<UnionDTO> unions) {
        if (Boolean.TRUE.equals(isCross)) {
            return;
        }
        Set<Long> ids = new HashSet<>();
        collectDatasourceIds(unions, ids);
        if (ids.size() > 1) {
            DEException.throwException("当前为单源模式，但画布已关联多个数据源，请切换为「跨源」后再试");
        }
    }

    private CoreDatasource findByPlatformDsId(Long platformDsId) {
        List<CoreDatasource> all = coreDatasourceMapper.selectList(new QueryWrapper<>());
        for (CoreDatasource item : all) {
            Long stored = platformBridge.extractPlatformDsId(item.getConfiguration());
            if (platformDsId.equals(stored)) {
                return item;
            }
        }
        return null;
    }
}
