package io.dataease.fork.platform;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.api.dataset.union.DatasetTableInfoDTO;
import io.dataease.api.dataset.union.UnionDTO;
import io.dataease.dataset.constant.DatasetTableType;
import io.dataease.dataset.manage.DatasetSQLManage;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.manage.DataSourceManage;
import io.dataease.engine.constant.ExtFieldConstant;
import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.extensions.datasource.dto.DatasetTableFieldDTO;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.DsTypeDTO;
import io.dataease.extensions.view.dto.ChartExtRequest;
import io.dataease.utils.JsonUtil;
import io.dataease.utils.LogUtil;
import jakarta.annotation.Resource;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 达梦/金仓：按平台 compatMode 覆盖标识符引号；
 * 平台源自定义 SQL / 表名里的 schema.table 在拼 Calcite SQL 前统一剥掉，覆盖图表/导出/总数等所有 getUnionSQLForEdit 入口。
 */
@Component("datasetSQLManage")
@Primary
public class PlatformDatasetSQLManage extends DatasetSQLManage {

    private final PlatformDatasourceBridge platformBridge;
    private final PlatformHttpClient platformHttp;

    @Resource
    private DataSourceManage dataSourceManage;

    public PlatformDatasetSQLManage(PlatformDatasourceBridge platformBridge, PlatformHttpClient platformHttp) {
        this.platformBridge = platformBridge;
        this.platformHttp = platformHttp;
    }

    @Override
    protected DsTypeDTO getDatasourceType(Map<Long, DatasourceSchemaDTO> dsMap, Long datasourceId) {
        DsTypeDTO dto = super.getDatasourceType(dsMap, datasourceId);
        if (dto == null || !PlatformDatasourceBridge.Compat.supports(dto.getType())) {
            return dto;
        }
        DatasourceSchemaDTO schema = dsMap == null ? null : dsMap.get(datasourceId);
        String configuration = schema == null ? null : schema.getConfiguration();
        String defaultMode = PlatformDatasourceBridge.Compat.defaultFor(dto.getType());
        PlatformDatasourceBridge.Compat.applyQuoting(
                dto,
                PlatformDatasourceBridge.Compat.fromConfiguration(configuration, defaultMode),
                defaultMode);
        return dto;
    }

    @Override
    public Map<String, Object> getUnionSQLForEdit(
            DatasetGroupInfoDTO dataTableInfoDTO,
            ChartExtRequest chartExtRequest,
            CoreDatasource coreDatasource,
            boolean isFromDataSet) throws Exception {
        Map<Long, String> preferredByDsId = new HashMap<>();
        if (dataTableInfoDTO != null) {
            // JOIN 同名列若共用 dataeaseName，内层会出现重复 AS → ambiguous；清冲突后由父类按表重算
            clearDuplicateDataeaseNames(dataTableInfoDTO);
            // 先从 schema.table 提取物理 schema，再剥裸名；避免金仓/PG 落到 public
            collectPreferredSchemasFromUnion(dataTableInfoDTO.getUnion(), preferredByDsId);
            normalizeUnionQualifiedNames(dataTableInfoDTO.getUnion());
        }
        Map<String, Object> sqlMap =
                super.getUnionSQLForEdit(dataTableInfoDTO, chartExtRequest, coreDatasource, isFromDataSet);
        Map<Long, DatasourceSchemaDTO> dsMap = extractDsMap(sqlMap);
        platformBridge.stampPreferredSchemasOntoDsMap(dsMap, preferredByDsId);
        // putObj2Map 时平台源 config 常无 schema → SQL 用了 s_a_{id}；
        // stamp 之后 config 有了 schema，上游 replaceSchemaAlias 会「有 schema 则不剥别名」，
        // 导致金仓 JDBC 收到 s_a_xxx.products。须把 SQL / schemaAlias 改成真实 schema。
        rewriteStaleCalciteSchemaAliases(sqlMap, dsMap, preferredByDsId);
        return sqlMap;
    }

    /**
     * 将遗留的 {@code s_a_{dsId}} 替换为物理 schema，并同步 DatasourceSchemaDTO.schemaAlias。
     */
    private void rewriteStaleCalciteSchemaAliases(
            Map<String, Object> sqlMap,
            Map<Long, DatasourceSchemaDTO> dsMap,
            Map<Long, String> preferredByDsId) {
        if (sqlMap == null || dsMap == null || dsMap.isEmpty()) {
            return;
        }
        Object sqlObj = sqlMap.get("sql");
        if (!(sqlObj instanceof String sql) || StringUtils.isBlank(sql)) {
            return;
        }
        String rewritten = sql;
        for (Map.Entry<Long, DatasourceSchemaDTO> entry : dsMap.entrySet()) {
            Long dsId = entry.getKey();
            DatasourceSchemaDTO ds = entry.getValue();
            if (dsId == null || ds == null) {
                continue;
            }
            String physical = preferredByDsId != null ? preferredByDsId.get(dsId) : null;
            if (StringUtils.isBlank(physical)) {
                physical = readSchemaFromConfiguration(ds.getConfiguration());
            }
            if (StringUtils.isBlank(physical)) {
                continue;
            }
            physical = physical.trim();
            String calciteAlias = String.format(io.dataease.constant.SQLConstants.SCHEMA, dsId);
            if (rewritten.contains(calciteAlias)) {
                rewritten = rewritten.replace(calciteAlias, physical);
            }
            // 与 SQL 一致，避免后续再按 s_a_ 拼装
            if (StringUtils.equals(ds.getSchemaAlias(), calciteAlias)
                    || StringUtils.isBlank(ds.getSchemaAlias())) {
                ds.setSchemaAlias(physical);
            }
        }
        if (!StringUtils.equals(sql, rewritten)) {
            sqlMap.put("sql", rewritten);
            LogUtil.info("rewrote stale Calcite schema aliases in union SQL for platform datasource");
        }
    }

    private static String readSchemaFromConfiguration(String configuration) {
        if (StringUtils.isBlank(configuration)) {
            return null;
        }
        try {
            Map<?, ?> map = JsonUtil.parseObject(configuration, Map.class);
            if (map == null || map.get("schema") == null) {
                return null;
            }
            String schema = String.valueOf(map.get("schema")).trim();
            return StringUtils.isNotBlank(schema) ? schema : null;
        } catch (Exception ex) {
            // 可选字段：坏 JSON 视为无 schema，由调用方跳过改写
            LogUtil.warn("readSchemaFromConfiguration failed: " + ex.getMessage());
            return null;
        }
    }

    /**
     * 原始字段 dataeaseName 重复时清空，避免 {@code AS f_xxx} 撞车。
     * 计算/分组字段别名按 id 生成，一般不冲突，保留不动。
     */
    private void clearDuplicateDataeaseNames(DatasetGroupInfoDTO dto) {
        Set<String> dupes = findDuplicateNormalAliases(dto.getAllFields());
        findDuplicateNormalAliasesInUnion(dto.getUnion(), dupes);
        if (dupes.isEmpty()) {
            return;
        }
        LogUtil.warn("clear duplicate dataeaseName aliases before union SQL: " + dupes);
        clearAliasesOnFields(dto.getAllFields(), dupes);
        clearAliasesInUnion(dto.getUnion(), dupes);
    }

    private static Set<String> findDuplicateNormalAliases(List<DatasetTableFieldDTO> fields) {
        Set<String> dupes = new HashSet<>();
        if (fields == null || fields.isEmpty()) {
            return dupes;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (DatasetTableFieldDTO f : fields) {
            if (f == null || StringUtils.isBlank(f.getDataeaseName())) {
                continue;
            }
            // 仅处理原始字段（extField 空/0）；计算/分组字段别名按 id 生成
            if (f.getExtField() != null
                    && !Objects.equals(f.getExtField(), ExtFieldConstant.EXT_NORMAL)) {
                continue;
            }
            counts.merge(f.getDataeaseName(), 1, Integer::sum);
        }
        counts.forEach((name, n) -> {
            if (n != null && n > 1) {
                dupes.add(name);
            }
        });
        return dupes;
    }

    private static void findDuplicateNormalAliasesInUnion(List<UnionDTO> unions, Set<String> dupes) {
        if (unions == null || unions.isEmpty()) {
            return;
        }
        Map<String, Integer> counts = new HashMap<>();
        collectUnionFieldAliasCounts(unions, counts);
        counts.forEach((name, n) -> {
            if (n != null && n > 1) {
                dupes.add(name);
            }
        });
    }

    private static void collectUnionFieldAliasCounts(List<UnionDTO> unions, Map<String, Integer> counts) {
        if (unions == null) {
            return;
        }
        for (UnionDTO union : unions) {
            if (union == null) {
                continue;
            }
            List<DatasetTableFieldDTO> fields = union.getCurrentDsFields();
            if (fields != null) {
                for (DatasetTableFieldDTO f : fields) {
                    if (f == null || StringUtils.isBlank(f.getDataeaseName())) {
                        continue;
                    }
                    if (f.getExtField() != null
                            && !Objects.equals(f.getExtField(), ExtFieldConstant.EXT_NORMAL)) {
                        continue;
                    }
                    counts.merge(f.getDataeaseName(), 1, Integer::sum);
                }
            }
            collectUnionFieldAliasCounts(union.getChildrenDs(), counts);
        }
    }

    private static void clearAliasesOnFields(List<DatasetTableFieldDTO> fields, Set<String> dupes) {
        if (fields == null || dupes.isEmpty()) {
            return;
        }
        for (DatasetTableFieldDTO f : fields) {
            if (f != null && f.getDataeaseName() != null && dupes.contains(f.getDataeaseName())) {
                f.setDataeaseName(null);
                f.setFieldShortName(null);
            }
        }
    }

    private static void clearAliasesInUnion(List<UnionDTO> unions, Set<String> dupes) {
        if (unions == null || dupes.isEmpty()) {
            return;
        }
        for (UnionDTO union : unions) {
            if (union == null) {
                continue;
            }
            clearAliasesOnFields(union.getCurrentDsFields(), dupes);
            clearAliasesInUnion(union.getChildrenDs(), dupes);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, DatasourceSchemaDTO> extractDsMap(Map<String, Object> sqlMap) {
        if (sqlMap == null) {
            return null;
        }
        Object dsMap = sqlMap.get("dsMap");
        if (dsMap instanceof Map<?, ?> map) {
            return (Map<Long, DatasourceSchemaDTO>) map;
        }
        return null;
    }

    /** 平台源表名若为 schema.table，记录物理 schema 供 JdbcSchema / currentSchema 绑定。 */
    private void collectPreferredSchemasFromUnion(List<UnionDTO> unions, Map<Long, String> out) {
        if (unions == null || unions.isEmpty()) {
            return;
        }
        for (UnionDTO union : unions) {
            if (union == null) {
                continue;
            }
            collectPreferredSchemaFromTable(union.getCurrentDs(), out);
            collectPreferredSchemasFromUnion(union.getChildrenDs(), out);
        }
    }

    private void collectPreferredSchemaFromTable(DatasetTableDTO datasetTableDTO, Map<Long, String> out) {
        if (datasetTableDTO == null
                || datasetTableDTO.getDatasourceId() == null
                || !StringUtils.equalsIgnoreCase(datasetTableDTO.getType(), DatasetTableType.DB)) {
            return;
        }
        DatasetTableInfoDTO tableInfoDTO =
                JsonUtil.parseObject(datasetTableDTO.getInfo(), DatasetTableInfoDTO.class);
        if (tableInfoDTO == null || StringUtils.isBlank(tableInfoDTO.getTable())) {
            return;
        }
        String table = tableInfoDTO.getTable().trim();
        int dot = table.indexOf('.');
        if (dot <= 0 || dot >= table.length() - 1) {
            return;
        }
        String physicalSchema = table.substring(0, dot).trim();
        if (StringUtils.isNotBlank(physicalSchema)) {
            out.put(datasetTableDTO.getDatasourceId(), physicalSchema);
        }
    }

    /** 递归处理 union 树上每个节点的 info.sql / info.table */
    public void normalizeUnionQualifiedNames(List<UnionDTO> unions) {
        if (unions == null || unions.isEmpty()) {
            return;
        }
        for (UnionDTO union : unions) {
            if (union == null) {
                continue;
            }
            if (union.getCurrentDs() != null) {
                normalizePlatformQualifiedNames(union.getCurrentDs());
            }
            if (union.getChildrenDs() != null && !union.getChildrenDs().isEmpty()) {
                normalizeUnionQualifiedNames(union.getChildrenDs());
            }
        }
    }

    /**
     * 平台源：SQL info / DB 表名里的 schema.table 归一成裸表名（预览 / 取字段 / 图表 / 导出同源）。
     */
    public void normalizePlatformQualifiedNames(DatasetTableDTO datasetTableDTO) {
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
    public static String stripSchemaQualifiedTables(String sql, String configuredSchema) {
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

    public String resolveJdbcSchema(CoreDatasource coreDatasource) {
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
}
