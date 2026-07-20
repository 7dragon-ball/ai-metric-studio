package io.dataease.fork.platform;

import io.dataease.api.dataset.dto.PreviewSqlDTO;
import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.api.dataset.union.DatasetTableInfoDTO;
import io.dataease.constant.CacheConstant;
import io.dataease.constant.SQLConstants;
import io.dataease.dataset.constant.DatasetTableType;
import io.dataease.dataset.manage.DatasetCacheManage;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.manage.DataSourceManage;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.extensions.datasource.dto.DatasetTableFieldDTO;
import io.dataease.extensions.datasource.dto.DatasourceRequest;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.TableField;
import io.dataease.extensions.datasource.factory.ProviderFactory;
import io.dataease.extensions.datasource.provider.Provider;
import io.dataease.i18n.Translator;
import io.dataease.utils.BeanUtils;
import io.dataease.utils.CacheUtils;
import io.dataease.utils.JsonUtil;
import io.dataease.utils.LogUtil;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 平台映射数据源：DB 表字段元数据走 ai-platform inner API，不经过 Calcite/SQL 方言转换。
 */
@Component("datasetDataManage")
@Primary
public class PlatformDatasetDataManage extends DatasetDataManage {

    private static final Pattern TABLE_REF_PATTERN = Pattern.compile(
            "(?i)\\b(?:from|join)\\s+(?:`([^`]+)`|\"([^\"]+)\"|([\\w$]+))(?:\\s+(?:as\\s+)?[\\w$]+)?");

    private static final Set<String> SQL_KEYWORDS = Set.of(
            "select", "where", "on", "and", "or", "as", "left", "right", "inner", "outer", "cross", "full", "natural");

    private final PlatformDatasourceBridge platformBridge;

    private final PlatformHttpClient platformHttp;

    private final PlatformDatasourceService platformDatasourceService;

    @Resource
    private DataSourceManage dataSourceManage;

    @Resource
    private DatasetCacheManage datasetCacheManage;

    public PlatformDatasetDataManage(
            PlatformDatasourceBridge platformBridge,
            PlatformHttpClient platformHttp,
            PlatformDatasourceService platformDatasourceService) {
        this.platformBridge = platformBridge;
        this.platformHttp = platformHttp;
        this.platformDatasourceService = platformDatasourceService;
    }

    @Override
    public Map<String, Object> previewDataWithLimit(
            DatasetGroupInfoDTO datasetGroupInfoDTO,
            Integer start,
            Integer count,
            boolean checkPermission,
            boolean encode) throws Exception {
        // 先清掉平台源残留 Error，再对齐 type，最后进入 core 的 DatasourceUtils.checkDsStatus
        if (datasetGroupInfoDTO != null) {
            platformDatasourceService.recoverErrorStatusesForUnion(datasetGroupInfoDTO.getUnion());
            platformDatasourceService.alignTypesFromExecBridgeForUnion(datasetGroupInfoDTO.getUnion());
        }
        return super.previewDataWithLimit(datasetGroupInfoDTO, start, count, checkPermission, encode);
    }

    @Override
    public Map<String, Object> previewSql(PreviewSqlDTO dto) throws DEException {
        if (dto != null && dto.getDatasourceId() != null) {
            CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(dto.getDatasourceId());
            platformDatasourceService.recoverStatusIfNeeded(coreDatasource);
            // 自定义 SQL 若写 schema.table，addSchema 会变成 s_a.`schema.table` 找不到；剥掉与 JDBC schema 一致的前缀
            stripConfiguredSchemaFromPreviewSql(dto, coreDatasource);
        }
        Map<String, Object> map = super.previewSql(dto);
        if (map != null) {
            try {
                enrichPreviewSqlFields(dto, map);
            } catch (Exception ex) {
                LogUtil.warn("Skip preview field description enrichment: " + ex.getMessage());
            }
        }
        return map;
    }

    /**
     * 保存 SQL 节点也会走 getTableFields（不是 previewSql），须同样剥 schema 前缀。
     */
    @Override
    public List<DatasetTableFieldDTO> getTableFields(DatasetTableDTO datasetTableDTO) throws Exception {
        normalizePlatformQualifiedNames(datasetTableDTO);
        if (isPlatformDbTableRequest(datasetTableDTO)) {
            return fetchPlatformDbTableFields(datasetTableDTO);
        }
        return super.getTableFields(datasetTableDTO);
    }

    /**
     * FROM/JOIN 中的 {@code configuredSchema.table} → {@code table}，避免 Calcite wrap 成整段表名。
     */
    private void stripConfiguredSchemaFromPreviewSql(PreviewSqlDTO dto, CoreDatasource coreDatasource) {
        if (dto == null || StringUtils.isBlank(dto.getSql()) || coreDatasource == null) {
            return;
        }
        String sql;
        try {
            sql = new String(Base64.getDecoder().decode(dto.getSql()));
        } catch (IllegalArgumentException ex) {
            sql = dto.getSql();
        }
        String rewritten = stripSchemaQualifiedTables(sql, resolveJdbcSchema(coreDatasource));
        if (StringUtils.equals(sql, rewritten)) {
            return;
        }
        dto.setSql(Base64.getEncoder().encodeToString(rewritten.getBytes()));
    }

    /**
     * 平台源：SQL info / DB 表名里的 schema.table 归一成裸表名（保存、取字段与预览同源）。
     */
    private void normalizePlatformQualifiedNames(DatasetTableDTO datasetTableDTO) {
        if (datasetTableDTO == null || datasetTableDTO.getDatasourceId() == null) {
            return;
        }
        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(datasetTableDTO.getDatasourceId());
        if (coreDatasource == null
                || !platformBridge.isPlatformMappedDatasource(
                        coreDatasource.getName(), coreDatasource.getConfiguration())) {
            return;
        }
        String jdbcSchema = resolveJdbcSchema(coreDatasource);
        DatasetTableInfoDTO tableInfoDTO =
                JsonUtil.parseObject(datasetTableDTO.getInfo(), DatasetTableInfoDTO.class);
        if (tableInfoDTO == null) {
            return;
        }
        boolean changed = false;
        if (StringUtils.equalsIgnoreCase(datasetTableDTO.getType(), DatasetTableType.SQL)
                && StringUtils.isNotBlank(tableInfoDTO.getSql())) {
            String sql;
            try {
                sql = new String(Base64.getDecoder().decode(tableInfoDTO.getSql()));
            } catch (IllegalArgumentException ex) {
                sql = tableInfoDTO.getSql();
            }
            String rewritten = stripSchemaQualifiedTables(sql, jdbcSchema);
            if (!StringUtils.equals(sql, rewritten)) {
                tableInfoDTO.setSql(Base64.getEncoder().encodeToString(rewritten.getBytes()));
                changed = true;
            }
        }
        if (StringUtils.isNotBlank(tableInfoDTO.getTable())) {
            String bare = PlatformCalciteProvider.stripMatchingSchemaPrefix(tableInfoDTO.getTable(), jdbcSchema);
            if (StringUtils.isBlank(jdbcSchema) && bare.contains(".")) {
                bare = bare.substring(bare.lastIndexOf('.') + 1);
            }
            if (!StringUtils.equals(tableInfoDTO.getTable(), bare)) {
                tableInfoDTO.setTable(bare);
                changed = true;
            }
        }
        if (changed) {
            datasetTableDTO.setInfo(JsonUtil.toJSONString(tableInfoDTO).toString());
        }
    }

    /**
     * 剥表引用前的 schema：优先剥 JDBC 配置的 schema；否则剥 FROM/JOIN 后任意 {@code a.b → b}。
     */
    private static String stripSchemaQualifiedTables(String sql, String configuredSchema) {
        if (StringUtils.isBlank(sql)) {
            return sql;
        }
        String rewritten = sql;
        if (StringUtils.isNotBlank(configuredSchema)
                && StringUtils.containsIgnoreCase(sql, configuredSchema + ".")) {
            rewritten = rewritten.replaceAll(
                    "(?i)\\b" + Pattern.quote(configuredSchema) + "\\.([\\w$]+)",
                    "$1");
        }
        // 兜底：平台 Calcite 只绑一个 schema，FROM/JOIN 的 schema.table 一律改裸名
        rewritten = rewritten.replaceAll(
                "(?i)\\b((?:FROM|JOIN)\\s+)([\\w$]+)\\.([\\w$]+)",
                "$1$3");
        return rewritten;
    }

    private String resolveJdbcSchema(CoreDatasource coreDatasource) {
        if (coreDatasource == null) {
            return null;
        }
        Long platformDsId = platformBridge.extractPlatformDsId(coreDatasource.getConfiguration());
        if (platformDsId == null) {
            return readSchemaFromStoredConfiguration(coreDatasource.getConfiguration());
        }
        try {
            Map<String, Object> bridge = platformHttp.getExecBridge(platformDsId, null);
            if (bridge != null && bridge.get("schema") != null) {
                String schema = String.valueOf(bridge.get("schema")).trim();
                if (StringUtils.isNotBlank(schema)) {
                    return schema;
                }
            }
        } catch (Exception ex) {
            LogUtil.warn("resolveJdbcSchema via exec-bridge failed: " + ex.getMessage());
        }
        return readSchemaFromStoredConfiguration(coreDatasource.getConfiguration());
    }

    private static String readSchemaFromStoredConfiguration(String configuration) {
        if (StringUtils.isBlank(configuration)) {
            return null;
        }
        try {
            Map<?, ?> map = (Map<?, ?>) JsonUtil.parseObject(configuration, Map.class);
            if (map == null || map.get("schema") == null) {
                return null;
            }
            String schema = String.valueOf(map.get("schema")).trim();
            return StringUtils.isNotBlank(schema) ? schema : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private void enrichPreviewSqlFields(PreviewSqlDTO dto, Map<String, Object> map) {
        if (dto == null || dto.getDatasourceId() == null) {
            return;
        }
        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(dto.getDatasourceId());
        if (coreDatasource == null
                || !platformBridge.isPlatformMappedDatasource(coreDatasource.getName(), coreDatasource.getConfiguration())) {
            return;
        }
        Long platformDsId = platformBridge.resolvePlatformDsId(coreDatasource.getName(), coreDatasource.getConfiguration());
        if (platformDsId == null) {
            return;
        }
        Object previewDataObj = map.get("data");
        if (!(previewDataObj instanceof Map<?, ?> previewData)) {
            return;
        }
        Object fieldsObj = previewData.get("fields");
        if (!(fieldsObj instanceof List<?> rawFields) || rawFields.isEmpty()) {
            return;
        }

        String sql = decodePreviewSql(dto.getSql());
        List<String> tableNames = extractTableNamesFromSql(sql);
        Map<String, String> descriptionByColumn = loadColumnDescriptions(platformDsId, tableNames);

        for (Object item : rawFields) {
            if (item instanceof DatasetTableFieldDTO field) {
                applyColumnDescription(field, descriptionByColumn);
            }
        }
    }

    private String decodePreviewSql(String encodedSql) {
        if (StringUtils.isBlank(encodedSql)) {
            return "";
        }
        try {
            return new String(Base64.getDecoder().decode(encodedSql));
        } catch (IllegalArgumentException ex) {
            return encodedSql;
        }
    }

    private List<String> extractTableNamesFromSql(String sql) {
        if (StringUtils.isBlank(sql)) {
            return List.of();
        }
        String normalized = sql.replaceAll("'[^']*'", " ").replaceAll("\"[^\"]*\"", " ");
        Set<String> tables = new LinkedHashSet<>();
        Matcher matcher = TABLE_REF_PATTERN.matcher(normalized);
        while (matcher.find()) {
            String tableRef = firstNonBlank(matcher.group(1), matcher.group(2), matcher.group(3));
            if (StringUtils.isBlank(tableRef)) {
                continue;
            }
            String tableName = tableRef;
            int dotIndex = tableRef.lastIndexOf('.');
            if (dotIndex >= 0 && dotIndex < tableRef.length() - 1) {
                tableName = tableRef.substring(dotIndex + 1);
            }
            if (isSqlKeyword(tableName)) {
                continue;
            }
            tables.add(tableName);
        }
        return new ArrayList<>(tables);
    }

    private Map<String, String> loadColumnDescriptions(Long platformDsId, List<String> tableNames) {
        Map<String, String> descriptionByColumn = new LinkedHashMap<>();
        List<String> tablesToQuery = new ArrayList<>(tableNames);
        if (tablesToQuery.isEmpty()) {
            List<Map<String, Object>> allTables = platformHttp.listTables(platformDsId, null);
            for (Map<String, Object> table : allTables) {
                String tableName = firstNonBlank(
                        table.get("tableName") != null ? String.valueOf(table.get("tableName")) : null,
                        table.get("name") != null ? String.valueOf(table.get("name")) : null);
                if (StringUtils.isNotBlank(tableName)) {
                    tablesToQuery.add(tableName);
                }
            }
        }
        for (String tableName : tablesToQuery) {
            if (StringUtils.isBlank(tableName)) {
                continue;
            }
            try {
                mergeColumnDescriptions(descriptionByColumn, platformHttp.listColumns(platformDsId, tableName));
            } catch (Exception ignored) {
                // SQL 中表名可能是物理名，平台 API 可能要求 display_name，忽略单表失败继续
            }
        }
        return descriptionByColumn;
    }

    private void mergeColumnDescriptions(Map<String, String> descriptionByColumn, List<Map<String, Object>> columns) {
        if (columns == null) {
            return;
        }
        for (Map<String, Object> column : columns) {
            if (column == null) {
                continue;
            }
            String columnName = column.get("name") != null ? String.valueOf(column.get("name")) : null;
            if (StringUtils.isBlank(columnName)) {
                continue;
            }
            Object descriptionObj = column.get("description");
            String description = descriptionObj != null ? String.valueOf(descriptionObj) : columnName;
            if (StringUtils.isNotBlank(description)) {
                descriptionByColumn.putIfAbsent(columnName.toLowerCase(Locale.ROOT), description);
            }
        }
    }

    private void applyColumnDescription(DatasetTableFieldDTO field, Map<String, String> descriptionByColumn) {
        if (field == null || descriptionByColumn.isEmpty()) {
            return;
        }
        String originName = field.getOriginName();
        if (StringUtils.isBlank(originName)) {
            return;
        }
        String description = descriptionByColumn.get(originName.toLowerCase(Locale.ROOT));
        if (StringUtils.isBlank(description) || StringUtils.equals(description, originName)) {
            return;
        }
        field.setName(description);
        field.setDescription(description);
    }

    private boolean isSqlKeyword(String word) {
        return SQL_KEYWORDS.contains(word.toLowerCase(Locale.ROOT));
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private boolean isPlatformDbTableRequest(DatasetTableDTO datasetTableDTO) {
        if (datasetTableDTO == null
                || datasetTableDTO.getDatasourceId() == null
                || !StringUtils.equalsIgnoreCase(datasetTableDTO.getType(), DatasetTableType.DB)) {
            return false;
        }
        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(datasetTableDTO.getDatasourceId());
        if (coreDatasource == null) {
            return false;
        }
        return platformBridge.isPlatformMappedDatasource(coreDatasource.getName(), coreDatasource.getConfiguration());
    }

    private List<DatasetTableFieldDTO> fetchPlatformDbTableFields(DatasetTableDTO datasetTableDTO) throws Exception {
        DatasetTableInfoDTO tableInfoDTO = JsonUtil.parseObject(datasetTableDTO.getInfo(), DatasetTableInfoDTO.class);
        // 侧栏走平台实时表列表，DE 表名缓存可能滞后于库侧新建表；校验前先清缓存再拉最新列表
        validatePlatformTable(datasetTableDTO.getDatasourceId(), tableInfoDTO.getTable());

        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(datasetTableDTO.getDatasourceId());
        if (coreDatasource == null) {
            DEException.throwException(Translator.get("i18n_invalid_ds"));
        }
        // 平台源：不信残留 Error，向平台重检一次；仍不可用再抛「数据源无效」
        if (!platformDatasourceService.recoverStatusIfNeeded(coreDatasource)) {
            DEException.throwException(Translator.get("i18n_invalid_ds"));
        }

        DatasourceSchemaDTO datasourceSchemaDTO = new DatasourceSchemaDTO();
        BeanUtils.copyBean(datasourceSchemaDTO, coreDatasource);
        datasourceSchemaDTO.setSchemaAlias(String.format(SQLConstants.SCHEMA, datasourceSchemaDTO.getId()));

        Provider provider = ProviderFactory.getProvider(coreDatasource.getType());
        DatasourceRequest datasourceRequest = new DatasourceRequest();
        datasourceRequest.setIsCross(datasetTableDTO.getIsCross());
        datasourceRequest.setDsList(Map.of(datasourceSchemaDTO.getId(), datasourceSchemaDTO));
        datasourceRequest.setTable(tableInfoDTO.getTable());

        List<TableField> tableFields = provider.fetchTableField(datasourceRequest);
        return transFields(tableFields, true);
    }

    /**
     * 平台源表校验：缓存未命中时刷新后再校验，避免「数据集表不存在」误报。
     */
    private void validatePlatformTable(Long datasourceId, String tableName) {
        if (datasourceId == null || StringUtils.isBlank(tableName)) {
            return;
        }
        List<String> cached = datasetCacheManage.getCachedTablesByDatasource(datasourceId);
        boolean exists = cached.isEmpty()
                || cached.stream().anyMatch(t -> StringUtils.equalsIgnoreCase(t, tableName));
        if (!exists) {
            CacheUtils.keyRemove(
                    CacheConstant.DatasetCacheConstant.DATASET_TABLE_CACHE,
                    String.valueOf(datasourceId));
        }
        datasetCacheManage.validateTable(datasourceId, tableName);
    }
}
