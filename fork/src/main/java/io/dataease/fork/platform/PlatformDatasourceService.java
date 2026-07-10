package io.dataease.fork.platform;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.dao.auto.mapper.CoreDatasourceMapper;
import io.dataease.datasource.provider.CalciteProvider;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasourceDTO;
import io.dataease.utils.BeanUtils;
import io.dataease.utils.IDUtils;
import io.dataease.utils.JsonUtil;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

@Service
public class PlatformDatasourceService {

    private final CoreDatasourceMapper coreDatasourceMapper;
    private final PlatformJdbcBridgeClient jdbcBridgeClient;
    private final PlatformDatasourceBridge platformBridge;
    private final PlatformMetadataClient metadataClient;
    private final CalciteProvider calciteProvider;

    public PlatformDatasourceService(
            CoreDatasourceMapper coreDatasourceMapper,
            PlatformJdbcBridgeClient jdbcBridgeClient,
            PlatformDatasourceBridge platformBridge,
            PlatformMetadataClient metadataClient,
            CalciteProvider calciteProvider) {
        this.coreDatasourceMapper = coreDatasourceMapper;
        this.jdbcBridgeClient = jdbcBridgeClient;
        this.platformBridge = platformBridge;
        this.metadataClient = metadataClient;
        this.calciteProvider = calciteProvider;
    }

    public Map<String, Object> bindPlatformDatasource(Long platformDsId, String displayName) {
        if (platformDsId == null) {
            DEException.throwException("platformDsId 不能为空");
        }
        CoreDatasource existing = findByPlatformDsId(platformDsId);
        if (existing != null) {
            Map<String, Object> result = new HashMap<>();
            result.put("id", String.valueOf(existing.getId()));
            result.put("platformDsId", platformDsId);
            result.put("name", existing.getName());
            result.put("type", existing.getType());
            return result;
        }

        Map<String, Object> bridge = jdbcBridgeClient.getExecBridge(platformDsId, null);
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

        DatasourceDTO datasourceDTO = new DatasourceDTO();
        BeanUtils.copyBean(datasourceDTO, datasource);
        calciteProvider.update(datasourceDTO);

        Map<String, Object> result = new HashMap<>();
        result.put("id", String.valueOf(datasource.getId()));
        result.put("platformDsId", platformDsId);
        result.put("name", datasource.getName());
        result.put("type", datasource.getType());
        return result;
    }

    public List<Map<String, Object>> listTables(Long platformDsId, String tableName) {
        return metadataClient.listTables(platformDsId, tableName);
    }

    public List<Map<String, Object>> listColumns(Long platformDsId, String tableName) {
        return metadataClient.listColumns(platformDsId, tableName);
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
