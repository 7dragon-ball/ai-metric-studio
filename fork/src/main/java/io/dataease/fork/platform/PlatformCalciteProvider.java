package io.dataease.fork.platform;



import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

import io.dataease.constant.SQLConstants;

import io.dataease.datasource.dao.auto.entity.CoreDatasource;

import io.dataease.datasource.manage.EngineManage;

import io.dataease.datasource.provider.CalciteProvider;

import io.dataease.exception.DEException;

import io.dataease.extensions.datasource.dto.DatasetTableDTO;

import io.dataease.extensions.datasource.dto.DatasourceDTO;

import io.dataease.extensions.datasource.dto.DatasourceRequest;

import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;

import io.dataease.dataset.utils.FieldUtils;

import io.dataease.extensions.datasource.dto.TableField;

import io.dataease.extensions.datasource.model.SQLMeta;

import io.dataease.i18n.Translator;

import io.dataease.utils.BeanUtils;

import io.dataease.utils.CommonThreadPool;

import io.dataease.utils.LogUtil;

import jakarta.annotation.Resource;

import java.sql.Connection;

import java.sql.SQLException;

import java.util.ArrayList;

import java.util.Arrays;

import java.util.HashMap;

import java.util.List;

import java.util.Map;

import java.util.stream.Collectors;

import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.schema.SchemaPlus;
import org.apache.commons.lang3.StringUtils;

import org.springframework.context.annotation.Primary;

import org.springframework.stereotype.Component;



/**

 * 覆盖 calciteProvider：所有 Calcite 执行前经 {@link PlatformDatasourceBridge} 解析 exec-bridge。

 */

@Primary

@Component("calciteProvider")

public class PlatformCalciteProvider extends CalciteProvider {



    private final PlatformDatasourceBridge platformBridge;

    private final PlatformHttpClient platformHttp;

    @Resource

    private EngineManage engineManage;

    @Resource

    private CommonThreadPool commonThreadPool;



    private static final long SCHEMA_REGISTER_TIMEOUT_MS = 15_000L;
    private static final long SCHEMA_REGISTER_POLL_MS = 50L;



    public PlatformCalciteProvider(PlatformDatasourceBridge platformBridge, PlatformHttpClient platformHttp) {

        this.platformBridge = platformBridge;

        this.platformHttp = platformHttp;

        LogUtil.info("PlatformCalciteProvider initialized");

    }



    @Override

    public Connection initConnection(Map<Long, DatasourceSchemaDTO> dsMap) throws SQLException {

        platformBridge.resolveExecBridgeConfigs(dsMap);

        return super.initConnection(dsMap);

    }



    @Override

    public void initConnectionPool() {

        LogUtil.info("PlatformCalciteProvider: begin init datasource pool (platform sources deferred)...");

        QueryWrapper<CoreDatasource> datasourceQueryWrapper = new QueryWrapper<>();

        List<CoreDatasource> coreDatasources = coreDatasourceMapper.selectList(datasourceQueryWrapper).stream()

                .filter(coreDatasource -> !Arrays.asList("folder", "API", "Excel", "ExcelRemote")

                        .contains(coreDatasource.getType()))

                .collect(Collectors.toList());

        CoreDatasource engine = engineManage.deEngine();

        if (engine != null) {

            coreDatasources.add(engine);

        }



        for (CoreDatasource coreDatasource : coreDatasources) {

            if (platformBridge.isPlatformMappedDatasource(coreDatasource.getName(), coreDatasource.getConfiguration())) {

                LogUtil.info("Defer platform datasource pool warmup: " + coreDatasource.getName());

                continue;

            }

            commonThreadPool.addTask(() -> {

                Map<Long, DatasourceSchemaDTO> dsMap = new HashMap<>();

                DatasourceSchemaDTO datasourceSchemaDTO = new DatasourceSchemaDTO();

                BeanUtils.copyBean(datasourceSchemaDTO, coreDatasource);

                datasourceSchemaDTO.setSchemaAlias(String.format(SQLConstants.SCHEMA, datasourceSchemaDTO.getId()));

                dsMap.put(datasourceSchemaDTO.getId(), datasourceSchemaDTO);

                try {

                    initConnection(dsMap);

                } catch (Exception ex) {

                    LogUtil.warn("Skip datasource pool warmup [" + coreDatasource.getName() + "]: " + ex.getMessage());

                }

            });

        }

        LogUtil.info("PlatformCalciteProvider: datasource pool warmup tasks=" + coreDatasources.size());

    }



    @Override
    public String checkStatus(DatasourceRequest datasourceRequest) throws Exception {
        Long platformDsId = resolvePlatformDsId(datasourceRequest);
        if (platformDsId != null) {
            platformHttp.checkDatasourceHealth(platformDsId);
            return "Success";
        }
        return super.checkStatus(datasourceRequest);
    }

    @Override

    public void update(DatasourceDTO datasourceDTO) throws DEException {

        platformBridge.resolvePlatformDatasource(datasourceDTO);

        super.update(datasourceDTO);

    }



    @Override

    public void updateDsPoolAfterCheckStatus(DatasourceDTO datasourceDTO) throws DEException {

        platformBridge.resolvePlatformDatasource(datasourceDTO);

        super.updateDsPoolAfterCheckStatus(datasourceDTO);

    }



    @Override

    public List<DatasetTableDTO> getTables(DatasourceRequest datasourceRequest) {

        Long platformDsId = resolvePlatformDsId(datasourceRequest);

        if (platformDsId == null) {

            return super.getTables(datasourceRequest);

        }

        String tableName = datasourceRequest.getTable() != null ? datasourceRequest.getTable() : null;

        List<Map<String, Object>> tables = platformHttp.listTables(platformDsId, tableName);

        List<DatasetTableDTO> result = new ArrayList<>();

        for (Map<String, Object> table : tables) {

            DatasetTableDTO dto = new DatasetTableDTO();

            String tableNameValue = String.valueOf(table.getOrDefault("tableName", table.get("name")));

            Object descriptionObj = table.get("description");

            String description = descriptionObj != null ? String.valueOf(descriptionObj) : null;

            dto.setTableName(tableNameValue);

            dto.setName(StringUtils.isNotBlank(description) ? description : tableNameValue);

            dto.setType("db");

            result.add(dto);

        }

        return result;

    }



    @Override

    public List<TableField> fetchTableField(DatasourceRequest datasourceRequest) throws DEException {

        Long platformDsId = resolvePlatformDsId(datasourceRequest);

        if (platformDsId == null) {

            return super.fetchTableField(datasourceRequest);

        }

        String tableName = datasourceRequest.getTable();

        // 自定义 SQL：仅带 query、无物理表名，走 Calcite 执行 LIMIT 0 解析字段
        if (StringUtils.isBlank(tableName)) {

            ensureDatasourceSchema(datasourceRequest);

            return super.fetchTableField(datasourceRequest);

        }

        List<Map<String, Object>> columns = platformHttp.listColumns(platformDsId, tableName);

        List<TableField> fields = new ArrayList<>();

        for (Map<String, Object> column : columns) {

            TableField field = new TableField();

            String columnName = String.valueOf(column.get("name"));

            String description = String.valueOf(column.getOrDefault("description", columnName));

            field.setOriginName(columnName);

            field.setName(description);

            String columnType = String.valueOf(column.getOrDefault("type", "VARCHAR"));

            field.setType(columnType);

            field.setFieldType(columnType);

            int deType = FieldUtils.transType2DeType(columnType);

            field.setDeExtractType(deType);

            field.setDeType(deType);

            Object primaryKey = column.get("primaryKey");

            field.setPrimaryKey(primaryKey instanceof Boolean b && b);

            fields.add(field);

        }

        return fields;

    }



    @Override

    public String rebuildSQL(String sql, SQLMeta sqlMeta, boolean crossDs, Map<Long, DatasourceSchemaDTO> dsMap) {

        platformBridge.resolveExecBridgeConfigs(dsMap);

        return super.rebuildSQL(sql, sqlMeta, crossDs, dsMap);

    }



    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap) throws DEException {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        if (!containsPlatformDatasource(dsMap)) {
            return super.transSqlDialect(sql, dsMap);
        }
        ensureSchemasRegistered(dsMap);
        // 平台数据源不做 JDBC 方言转换（连接池懒加载，super 会因无连接报「请检查数据源的有效性」）
        return sql;
    }



    private boolean containsPlatformDatasource(Map<Long, DatasourceSchemaDTO> dsMap) {

        if (dsMap == null || dsMap.isEmpty()) {

            return false;

        }

        for (DatasourceSchemaDTO ds : dsMap.values()) {

            if (platformBridge.isPlatformMappedDatasource(ds.getName(), ds.getConfiguration())) {

                return true;

            }

        }

        return false;

    }



    @Override

    public Map<String, Object> jdbcFetchResultField(DatasourceRequest datasourceRequest) throws DEException {

        ensureDatasourceSchema(datasourceRequest);

        return super.jdbcFetchResultField(datasourceRequest);

    }



    private void ensureDatasourceSchema(DatasourceRequest request) {

        if (request == null || request.getDsList() == null || request.getDsList().isEmpty()) {

            return;

        }

        platformBridge.resolveExecBridgeConfigs(request.getDsList());

        ensureSchemasRegistered(request.getDsList());

        DatasourceSchemaDTO value = request.getDsList().entrySet().iterator().next().getValue();

        request.setDatasource(value);

    }



    private void ensureSchemasRegistered(Map<Long, DatasourceSchemaDTO> dsMap) {

        if (dsMap == null || dsMap.isEmpty()) {

            return;

        }

        for (DatasourceSchemaDTO ds : dsMap.values()) {

            if (!platformBridge.isPlatformMappedDatasource(ds.getName(), ds.getConfiguration())) {

                continue;

            }

            try {

                if (StringUtils.isBlank(ds.getSchemaAlias())) {

                    ds.setSchemaAlias(String.format(SQLConstants.SCHEMA, ds.getId()));

                }

                if (getRootSchema().getSubSchema(ds.getSchemaAlias()) == null) {

                    initConnection(Map.of(ds.getId(), ds));

                    waitForSchemaRegistered(ds.getSchemaAlias(), ds.getName());

                }

            } catch (DEException ex) {

                throw ex;

            } catch (Exception ex) {

                LogUtil.error("Platform schema registration failed [" + ds.getName() + "]", ex);

                DEException.throwException(Translator.get("i18n_check_datasource_connection") + ": " + ex.getMessage());

            }

        }

    }



    private SchemaPlus getRootSchema() {
        try {
            return take().unwrap(CalciteConnection.class).getRootSchema();
        } catch (SQLException ex) {
            DEException.throwException(Translator.get("i18n_check_datasource_connection") + ": " + ex.getMessage());
            return null;
        }
    }

    private void waitForSchemaRegistered(String schemaAlias, String dsName) {
        long deadline = System.currentTimeMillis() + SCHEMA_REGISTER_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (getRootSchema().getSubSchema(schemaAlias) != null) {
                return;
            }
            try {
                Thread.sleep(SCHEMA_REGISTER_POLL_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                DEException.throwException(Translator.get("i18n_check_datasource_connection") + ": interrupted");
            }
        }
        DEException.throwException(
                Translator.get("i18n_check_datasource_connection") + " (schema not registered: " + dsName + ")");
    }



    private Long resolvePlatformDsId(DatasourceRequest request) {

        if (request == null) {

            return null;

        }

        if (request.getDatasource() != null) {

            Long platformDsId = platformBridge.extractPlatformDsId(request.getDatasource().getConfiguration());

            if (platformDsId != null) {

                return platformDsId;

            }

        }

        if (request.getDsList() != null) {

            for (DatasourceSchemaDTO ds : request.getDsList().values()) {

                Long platformDsId = platformBridge.extractPlatformDsId(ds.getConfiguration());

                if (platformDsId != null) {

                    return platformDsId;

                }

            }

        }

        return null;

    }

}


