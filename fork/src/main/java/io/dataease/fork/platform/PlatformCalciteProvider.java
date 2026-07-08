package io.dataease.fork.platform;

import io.dataease.datasource.provider.CalciteProvider;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.extensions.datasource.dto.DatasourceRequest;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.TableField;
import io.dataease.extensions.datasource.model.SQLMeta;
import io.dataease.i18n.Translator;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 覆盖 calciteProvider：预览/发布前将 platform_ds_id 解析为 exec-bridge 临时 JDBC。
 */
@Primary
@Component("calciteProvider")
public class PlatformCalciteProvider extends CalciteProvider {

    private final PlatformDatasourceBridge platformBridge;
    private final PlatformMetadataClient metadataClient;

    public PlatformCalciteProvider(PlatformDatasourceBridge platformBridge, PlatformMetadataClient metadataClient) {
        this.platformBridge = platformBridge;
        this.metadataClient = metadataClient;
    }

    @Override
    public Connection initConnection(Map<Long, DatasourceSchemaDTO> dsMap) throws SQLException {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        return super.initConnection(dsMap);
    }

    @Override
    public List<DatasetTableDTO> getTables(DatasourceRequest datasourceRequest) {
        Long platformDsId = resolvePlatformDsId(datasourceRequest);
        if (platformDsId == null) {
            return super.getTables(datasourceRequest);
        }
        String tableName = datasourceRequest.getTable() != null ? datasourceRequest.getTable() : null;
        List<Map<String, Object>> tables = metadataClient.listTables(platformDsId, tableName);
        List<DatasetTableDTO> result = new ArrayList<>();
        for (Map<String, Object> table : tables) {
            DatasetTableDTO dto = new DatasetTableDTO();
            String name = String.valueOf(table.getOrDefault("tableName", table.get("name")));
            dto.setTableName(name);
            dto.setName(name);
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
        if (StringUtils.isBlank(tableName)) {
            DEException.throwException(Translator.get("i18n_check_datasource_connection"));
        }
        List<Map<String, Object>> columns = metadataClient.listColumns(platformDsId, tableName);
        List<TableField> fields = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            TableField field = new TableField();
            String columnName = String.valueOf(column.get("name"));
            String description = String.valueOf(column.getOrDefault("description", columnName));
            field.setOriginName(columnName);
            field.setName(description);
            field.setFieldType(String.valueOf(column.getOrDefault("type", "VARCHAR")));
            Object primaryKey = column.get("primaryKey");
            field.setPrimaryKey(primaryKey instanceof Boolean b && b);
            fields.add(field);
        }
        return fields;
    }

    private Long resolvePlatformDsId(DatasourceRequest request) {
        if (request == null || request.getDatasource() == null) {
            return null;
        }
        return platformBridge.extractPlatformDsId(request.getDatasource().getConfiguration());
    }

    @Override
    public String rebuildSQL(String sql, SQLMeta sqlMeta, boolean crossDs, Map<Long, DatasourceSchemaDTO> dsMap) {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        return super.rebuildSQL(sql, sqlMeta, crossDs, dsMap);
    }

    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap) throws DEException {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        return super.transSqlDialect(sql, dsMap);
    }
}
