package io.dataease.fork.platform;



import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

import io.dataease.datasource.dao.auto.entity.CoreDatasource;

import io.dataease.datasource.dao.auto.mapper.CoreDatasourceMapper;

import io.dataease.exception.DEException;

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


