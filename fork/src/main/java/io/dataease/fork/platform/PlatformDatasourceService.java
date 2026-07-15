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

        CoreDatasource datasource = new CoreDatasource();
        datasource.setId(IDUtils.snowID());
        datasource.setPid(0L);
        datasource.setName(StringUtils.defaultIfBlank(displayName, "platform-" + platformDsId));
        datasource.setType(calciteType);
        datasource.setConfiguration(JsonUtil.toJSONString(platformBridge.buildStoredConfiguration(platformDsId)).toString());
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
