package io.dataease.fork.platform;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.dataease.constant.SQLConstants;
import io.dataease.dataset.utils.FieldUtils;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.manage.EngineManage;
import io.dataease.datasource.provider.CalciteProvider;
import io.dataease.datasource.security.JdbcUrlSecurityPolicy;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.extensions.datasource.dto.DatasourceDTO;
import io.dataease.extensions.datasource.dto.DatasourceRequest;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.TableField;
import io.dataease.extensions.datasource.model.SQLMeta;
import io.dataease.extensions.datasource.vo.DatasourceConfiguration;
import io.dataease.i18n.Translator;
import io.dataease.utils.BeanUtils;
import io.dataease.utils.CommonThreadPool;
import io.dataease.utils.JsonUtil;
import io.dataease.utils.LogUtil;
import jakarta.annotation.Resource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.calcite.adapter.jdbc.JdbcSchema;
import org.apache.calcite.config.Lex;
import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.schema.Schema;
import org.apache.calcite.schema.SchemaPlus;
import org.apache.calcite.sql.SqlDialect;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.dialect.MysqlSqlDialect;
import org.apache.calcite.sql.dialect.MssqlSqlDialect;
import org.apache.calcite.sql.dialect.OracleSqlDialect;
import org.apache.calcite.sql.dialect.PostgresqlSqlDialect;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.commons.dbcp2.BasicDataSource;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
/**
 * 覆盖 calciteProvider：所有 Calcite 执行前经 {@link PlatformDatasourceBridge} 解析 exec-bridge。
 */
@Primary
@Component("calciteProvider")
public class PlatformCalciteProvider extends CalciteProvider {
    private static final Pattern FETCH_NEXT_PATTERN = Pattern.compile(
            "(?i)\\bOFFSET\\s+(\\d+)\\s+ROWS\\s+FETCH\\s+NEXT\\s+(\\d+)\\s+ROWS\\s+ONLY");

    private final PlatformDatasourceBridge platformBridge;
    private final PlatformHttpClient platformHttp;
    /** alias → 已注册的 JDBC catalog(schema)，变化时强制重建连接池 */
    private final ConcurrentHashMap<String, String> registeredCatalogByAlias = new ConcurrentHashMap<>();
    /** 跨源 schema 注册串行化，避免并发 remove/add 导致 prepare 时 Object 's_a_…' not found */
    private final Object schemaRegisterLock = new Object();
    @Resource
    private EngineManage engineManage;
    @Resource
    private CommonThreadPool commonThreadPool;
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
            DatasourceDTO ds = datasourceRequest != null ? datasourceRequest.getDatasource() : null;
            String dsTag = String.format("msDsId=%s, name=%s, type=%s, platformDsId=%s",
                    ds != null ? ds.getId() : null,
                    ds != null ? ds.getName() : null,
                    ds != null ? ds.getType() : null,
                    platformDsId);
            try {
                platformHttp.checkDatasourceHealth(platformDsId);
            } catch (Exception e) {
                LogUtil.error("Platform datasource health check failed [" + dsTag + "]: " + e.getMessage());
                DEException.throwException("数据源连通性检查失败 [" + dsTag + "]: " + e.getMessage());
            }
            return "Success";
        }
        return super.checkStatus(datasourceRequest);
    }
    @Override
    public void update(DatasourceDTO datasourceDTO) throws DEException {
        platformBridge.resolvePlatformDatasource(datasourceDTO);
        super.update(datasourceDTO);
    }
    /**
     * 平台源不进 Calcite 池，定时探活无需维护；非平台源仍走 DE 逻辑（先 take 避免 connection null）。
     */
    @Override
    public boolean skipScheduledStatusMaintenance(DatasourceDTO datasourceDTO) {
        return datasourceDTO != null
                && platformBridge.isPlatformMappedDatasource(datasourceDTO.getName(), datasourceDTO.getConfiguration());
    }

    @Override
    public void updateDsPoolAfterCheckStatus(DatasourceDTO datasourceDTO) throws DEException {
        if (skipScheduledStatusMaintenance(datasourceDTO)) {
            return;
        }
        // DE 原实现直接 connection.unwrap，池未暖时 NPE；与 update/delete 对齐
        take();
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
        String configuredSchema = readConfiguredSchema(datasourceRequest);
        List<DatasetTableDTO> result = new ArrayList<>();
        for (Map<String, Object> table : tables) {
            DatasetTableDTO dto = new DatasetTableDTO();
            // tableName=物理名，name=展示名；旧接口二者相同
            String physicalName = firstNonBlank(
                    table.get("tableName") != null ? String.valueOf(table.get("tableName")) : null,
                    table.get("table_name") != null ? String.valueOf(table.get("table_name")) : null,
                    table.get("name") != null ? String.valueOf(table.get("name")) : null);
            physicalName = stripMatchingSchemaPrefix(physicalName, configuredSchema);
            String displayName = firstNonBlank(
                    table.get("name") != null ? String.valueOf(table.get("name")) : null,
                    table.get("description") != null ? String.valueOf(table.get("description")) : null,
                    physicalName);
            Object descriptionObj = table.get("description");
            String description = descriptionObj != null ? String.valueOf(descriptionObj) : null;
            dto.setTableName(physicalName);
            dto.setName(StringUtils.isNotBlank(description) ? description : displayName);
            dto.setType("db");
            result.add(dto);
        }
        return result;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value) && !"null".equalsIgnoreCase(value)) {
                return value;
            }
        }
        return null;
    }
    @Override
    public List<TableField> fetchTableField(DatasourceRequest datasourceRequest) throws DEException {
        Long platformDsId = resolvePlatformDsId(datasourceRequest);
        if (platformDsId == null) {
            return super.fetchTableField(datasourceRequest);
        }
        String tableName = datasourceRequest.getTable();
        // 自定义 SQL：无物理表名 → 平台执行 LIMIT 0 解析字段（勿 JDBC 打开共享 DuckDB）
        if (StringUtils.isBlank(tableName)) {
            if (isPlatformDuckdbRequest(datasourceRequest)) {
                platformBridge.resolveExecBridgeConfigs(datasourceRequest.getDsList());
                Map<String, Object> preview = fetchDuckdbViaPlatform(wrapLimitZero(datasourceRequest));
                @SuppressWarnings("unchecked")
                List<TableField> fields = (List<TableField>) preview.getOrDefault("fields", List.of());
                return fields;
            }
            ensureDatasourceSchema(datasourceRequest);
            return super.fetchTableField(datasourceRequest);
        }
        List<Map<String, Object>> columns = platformHttp.listColumns(platformDsId, tableName);
        if (columns == null || columns.isEmpty()) {
            // 勿静默返回 []：前端会当成成功并展示「字段选择(0/0)」
            DEException.throwException(
                    "表「" + tableName + "」未获取到字段，请确认表多多/主题库中已配置列结构，或重新导入数据");
        }
        List<TableField> fields = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            TableField field = new TableField();
            String columnName = String.valueOf(column.get("name"));
            String description = String.valueOf(column.getOrDefault("description", columnName));
            field.setOriginName(columnName);
            field.setName(description);
            String columnType = String.valueOf(column.getOrDefault("type", "VARCHAR"));
            if (StringUtils.isBlank(columnType) || "null".equalsIgnoreCase(columnType)) {
                columnType = "VARCHAR";
            }
            field.setType(columnType);
            field.setFieldType(columnType);
            int deType = FieldUtils.transType2DeType(columnType.toUpperCase(Locale.ROOT));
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
        // 跨源：基类 rebuildSQL 直接 return sql，不进 transSqlDialect；非 duckdb 须注册
        if (crossDs && !isAllPlatformDuckdb(dsMap)) {
            ensureSchemasRegistered(dsMap);
        }
        String rebuilt = super.rebuildSQL(sql, sqlMeta, crossDs, dsMap);
        rebuilt = rewriteDuckdbDisplayNames(dsMap, rebuilt);
        // 跨源必须保留 s_a_{id} 给 Calcite；仅单源 JDBC 才换成物理 schema
        if (!crossDs) {
            rebuilt = rewriteStaleSchemaAliasInQuery(dsMap, rebuilt);
        }
        return rebuilt;
    }

    @Override
    public Map<String, Object> jdbcFetchResultField(DatasourceRequest datasourceRequest) throws DEException {
        if (datasourceRequest != null && datasourceRequest.getDsList() != null) {
            platformBridge.resolveExecBridgeConfigs(datasourceRequest.getDsList());
        }
        if (isPlatformDuckdbRequest(datasourceRequest)) {
            return fetchDuckdbViaPlatform(datasourceRequest);
        }
        ensureDatasourceSchema(datasourceRequest);
        if (datasourceRequest != null) {
            String query = rewriteDuckdbDisplayNames(datasourceRequest.getDsList(), datasourceRequest.getQuery());
            // jdbcFetchResultField 本身是单源路径；仍避免误伤
            if (!Boolean.TRUE.equals(datasourceRequest.getIsCross())) {
                query = rewriteStaleSchemaAliasInQuery(datasourceRequest.getDsList(), query);
            }
            datasourceRequest.setQuery(query);
        }
        return super.jdbcFetchResultField(datasourceRequest);
    }

    /**
     * 单源 JDBC 兜底：SQL 仍带 s_a_{id} 且 config 已有物理 schema 时替换。
     * 跨源禁止：Calcite 只认注册名 s_a_{id}。
     */
    private String rewriteStaleSchemaAliasInQuery(Map<Long, DatasourceSchemaDTO> dsMap, String sql) {
        if (StringUtils.isBlank(sql) || dsMap == null || dsMap.isEmpty()) {
            return sql;
        }
        String result = sql;
        for (Map.Entry<Long, DatasourceSchemaDTO> entry : dsMap.entrySet()) {
            Long dsId = entry.getKey();
            DatasourceSchemaDTO ds = entry.getValue();
            if (dsId == null || ds == null) {
                continue;
            }
            String physical = readSchemaFromConfiguration(ds.getConfiguration());
            if (StringUtils.isBlank(physical)) {
                continue;
            }
            String calciteAlias = String.format(SQLConstants.SCHEMA, dsId);
            if (result.contains(calciteAlias)) {
                result = result.replace(calciteAlias, physical.trim());
            }
        }
        return result;
    }

    /**
     * 方案 A：表多多/主题库 SQL 只走平台 HTTP，Metric 进程不打开共享 storage.duckdb。
     */
    private static DatasourceRequest wrapLimitZero(DatasourceRequest request) {
        String query = StringUtils.defaultString(request.getQuery()).trim();
        if (StringUtils.isBlank(query)) {
            return request;
        }
        String upper = query.toUpperCase();
        if (!upper.contains(" LIMIT ")) {
            // 仅取元数据：套一层 LIMIT 0，避免全表扫描
            request.setQuery("SELECT * FROM (" + query + ") AS _ms_field_probe LIMIT 0");
        }
        return request;
    }

    private Map<String, Object> fetchDuckdbViaPlatform(DatasourceRequest datasourceRequest) throws DEException {
        Long platformDsId = resolvePlatformDsId(datasourceRequest);
        if (platformDsId == null) {
            DEException.throwException("平台 DuckDB 数据源缺少 platformDsId");
        }
        String sql = rewriteDuckdbDisplayNames(datasourceRequest.getDsList(), datasourceRequest.getQuery());
        sql = normalizeSqlForDuckdb(sql);
        if (StringUtils.isBlank(sql)) {
            DEException.throwException("SQL ERROR: empty query");
        }
        try {
            Map<String, Object> remote = platformHttp.executeOfflineQuery(platformDsId, sql);
            if (remote != null && remote.get("error") != null) {
                DEException.throwException("SQL ERROR: " + remote.get("error"));
            }
            List<Map<String, Object>> rows = extractOfflineRows(remote);
            return toDePreviewResult(rows, extractOfflineColumns(remote));
        } catch (DEException ex) {
            throw ex;
        } catch (Exception ex) {
            DEException.throwException("SQL ERROR: " + ex.getMessage());
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractOfflineRows(Map<String, Object> remote) {
        if (remote == null || remote.get("data") == null) {
            return List.of();
        }
        Object data = remote.get("data");
        if (data instanceof List<?> list) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    rows.add((Map<String, Object>) map);
                }
            }
            return rows;
        }
        return List.of();
    }

    private static List<String> extractOfflineColumns(Map<String, Object> remote) {
        if (remote == null || remote.get("columns") == null) {
            return List.of();
        }
        Object columns = remote.get("columns");
        if (columns instanceof List<?> list) {
            List<String> names = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    names.add(String.valueOf(item));
                }
            }
            return names;
        }
        return List.of();
    }

    private static Map<String, Object> toDePreviewResult(List<Map<String, Object>> rows, List<String> columnsHint) {
        List<TableField> fieldList = new ArrayList<>();
        List<String[]> dataList = new LinkedList<>();
        List<String> columns;
        if (rows != null && !rows.isEmpty()) {
            columns = new ArrayList<>(rows.get(0).keySet());
        } else if (columnsHint != null && !columnsHint.isEmpty()) {
            columns = columnsHint;
        } else {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("fields", fieldList);
            empty.put("data", dataList);
            return empty;
        }
        for (String column : columns) {
            TableField field = new TableField();
            field.setOriginName(column);
            field.setName(column);
            Object sample = (rows != null && !rows.isEmpty()) ? rows.get(0).get(column) : null;
            String type = sample == null ? "VARCHAR" : sample.getClass().getSimpleName();
            field.setType(type);
            field.setFieldType(type);
            int deType = FieldUtils.transType2DeType(type);
            field.setDeExtractType(deType);
            field.setDeType(deType);
            fieldList.add(field);
        }
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                String[] values = new String[columns.size()];
                for (int i = 0; i < columns.size(); i++) {
                    Object value = row.get(columns.get(i));
                    values[i] = value == null ? null : String.valueOf(value);
                }
                dataList.add(values);
            }
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("fields", fieldList);
        map.put("data", dataList);
        return map;
    }

    /** Calcite/PG 方言偶发 FETCH NEXT；DuckDB 更稳妥用 LIMIT/OFFSET。 */
    static String normalizeSqlForDuckdb(String sql) {
        if (StringUtils.isBlank(sql)) {
            return sql;
        }
        Matcher matcher = FETCH_NEXT_PATTERN.matcher(sql);
        if (matcher.find()) {
            return matcher.replaceFirst("LIMIT " + matcher.group(2) + " OFFSET " + matcher.group(1));
        }
        return sql;
    }

    private boolean isPlatformDuckdbRequest(DatasourceRequest request) {
        if (request == null || request.getDsList() == null || request.getDsList().isEmpty()) {
            return false;
        }
        DatasourceSchemaDTO ds = request.getDsList().entrySet().iterator().next().getValue();
        return ds != null
                && "duckdb".equalsIgnoreCase(ds.getType())
                && platformBridge.extractPlatformDsId(ds.getConfiguration()) != null;
    }

    private void ensureDatasourceSchema(DatasourceRequest request) {
        if (request == null || request.getDsList() == null || request.getDsList().isEmpty()) {
            return;
        }
        platformBridge.resolveExecBridgeConfigs(request.getDsList());
        DatasourceSchemaDTO value = request.getDsList().entrySet().iterator().next().getValue();
        request.setDatasource(value);
        // duckdb：不注册 JDBC，避免打开共享文件
        if (value != null && "duckdb".equalsIgnoreCase(value.getType())) {
            return;
        }
        ensureSchemasRegistered(request.getDsList());
    }

    /**
     * 表多多/主题库侧栏展示名与 DuckDB 物理表名不同；若 SQL 仍带展示名则替换为物理名。
     */
    private String rewriteDuckdbDisplayNames(Map<Long, DatasourceSchemaDTO> dsMap, String sql) {
        if (StringUtils.isBlank(sql) || dsMap == null || dsMap.isEmpty()) {
            return sql;
        }
        DatasourceSchemaDTO ds = dsMap.entrySet().iterator().next().getValue();
        if (ds == null || !"duckdb".equalsIgnoreCase(ds.getType())) {
            return sql;
        }
        Long platformDsId = platformBridge.extractPlatformDsId(ds.getConfiguration());
        if (platformDsId == null) {
            return sql;
        }
        try {
            List<Map<String, Object>> tables = platformHttp.listTables(platformDsId, null);
            if (tables == null || tables.isEmpty()) {
                return sql;
            }
            List<String[]> replacements = new ArrayList<>();
            for (Map<String, Object> table : tables) {
                String display = firstNonBlank(
                        table.get("name") != null ? String.valueOf(table.get("name")) : null,
                        table.get("description") != null ? String.valueOf(table.get("description")) : null);
                String physical = firstNonBlank(
                        table.get("tableName") != null ? String.valueOf(table.get("tableName")) : null,
                        table.get("table_name") != null ? String.valueOf(table.get("table_name")) : null);
                if (StringUtils.isBlank(display) || StringUtils.isBlank(physical) || display.equals(physical)) {
                    continue;
                }
                replacements.add(new String[]{display, physical});
            }
            replacements.sort((a, b) -> Integer.compare(b[0].length(), a[0].length()));
            String result = sql;
            for (String[] pair : replacements) {
                result = replaceDisplayTableToken(result, pair[0], pair[1]);
            }
            return result;
        } catch (Exception ex) {
            LogUtil.warn("rewriteDuckdbDisplayNames skipped: " + ex.getMessage());
            return sql;
        }
    }

    static String replaceDisplayTableToken(String sql, String displayName, String physicalName) {
        if (StringUtils.isAnyBlank(sql, displayName, physicalName)) {
            return sql;
        }
        String quoted = Pattern.quote(displayName);
        Pattern pattern = Pattern.compile(
                "(?<![\\w\\u4e00-\\u9fff])([\"'`]?)" + quoted + "\\1(?![\\w\\u4e00-\\u9fff])");
        return pattern.matcher(sql).replaceAll("$1" + Matcher.quoteReplacement(physicalName) + "$1");
    }

    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap, boolean forSqlbot) throws DEException {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        if (!containsPlatformDatasource(dsMap)) {
            return super.transSqlDialect(sql, dsMap, forSqlbot);
        }
        // duckdb 不注册 JDBC，仅做方言转换
        if (!isAllPlatformDuckdb(dsMap)) {
            ensureSchemasRegistered(dsMap);
        }
        return convertDialectWithoutJdbc(sql, dsMap);
    }

    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap) throws DEException {
        return transSqlDialect(sql, dsMap, false);
    }

    @Override
    public SqlDialect getDialect(DatasourceSchemaDTO coreDatasource) {
        if (coreDatasource != null && "duckdb".equalsIgnoreCase(coreDatasource.getType())) {
            return PostgresqlSqlDialect.DEFAULT;
        }
        if (coreDatasource != null && PlatformDatasourceBridge.Compat.supports(coreDatasource.getType())) {
            return dialectByCompatMode(
                    coreDatasource, PlatformDatasourceBridge.Compat.defaultFor(coreDatasource.getType()));
        }
        return super.getDialect(coreDatasource);
    }

    private SqlDialect dialectByCompatMode(DatasourceSchemaDTO coreDatasource, String defaultMode) {
        String mode = PlatformDatasourceBridge.Compat.fromConfiguration(
                coreDatasource == null ? null : coreDatasource.getConfiguration(), defaultMode);
        return switch (mode) {
            case PlatformDatasourceBridge.Compat.MYSQL -> MysqlSqlDialect.DEFAULT;
            case PlatformDatasourceBridge.Compat.PG -> PostgresqlSqlDialect.DEFAULT;
            case PlatformDatasourceBridge.Compat.SQLSERVER ->
                    new MssqlSqlDialect(
                            MssqlSqlDialect.DEFAULT_CONTEXT,
                            coreDatasource == null ? null : coreDatasource.getDsVersion());
            default ->
                    new OracleSqlDialect(
                            OracleSqlDialect.DEFAULT_CONTEXT,
                            coreDatasource == null ? null : coreDatasource.getDsVersion());
        };
    }

    private String convertDialectWithoutJdbc(String sql, Map<Long, DatasourceSchemaDTO> dsMap) {
        DatasourceSchemaDTO value = dsMap.entrySet().iterator().next().getValue();
        try {
            SqlParser parser = SqlParser.create(sql, SqlParser.Config.DEFAULT.withLex(Lex.JAVA));
            SqlNode sqlNode = parser.parseStmt();
            return sqlNode.toSqlString(getDialect(value)).toString();
        } catch (Exception e) {
            DEException.throwException(e.getMessage());
            return sql;
        }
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

    private boolean isAllPlatformDuckdb(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null || dsMap.isEmpty()) {
            return false;
        }
        for (DatasourceSchemaDTO ds : dsMap.values()) {
            if (ds == null || !"duckdb".equalsIgnoreCase(ds.getType())
                    || platformBridge.extractPlatformDsId(ds.getConfiguration()) == null) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Map<String, Object> fetchResultField(DatasourceRequest datasourceRequest) throws DEException {
        if (datasourceRequest != null && datasourceRequest.getDsList() != null && !datasourceRequest.getDsList().isEmpty()) {
            platformBridge.resolveExecBridgeConfigs(datasourceRequest.getDsList());
            // 单源 duckdb：走 HTTP，勿进 Calcite 联邦
            if (Boolean.FALSE.equals(datasourceRequest.getIsCross()) || datasourceRequest.getIsCross() == null) {
                if (isPlatformDuckdbRequest(datasourceRequest)) {
                    return fetchDuckdbViaPlatform(datasourceRequest);
                }
            }
            if (containsPlatformDuckdb(datasourceRequest.getDsList())
                    && Boolean.TRUE.equals(datasourceRequest.getIsCross())) {
                DEException.throwException("表多多/主题库暂不支持与其它数据源跨源预览，请改用单源");
            }
            ensureSchemasRegistered(datasourceRequest.getDsList());
            String query = rewriteDuckdbDisplayNames(datasourceRequest.getDsList(), datasourceRequest.getQuery());
            if (!Boolean.TRUE.equals(datasourceRequest.getIsCross())) {
                query = rewriteStaleSchemaAliasInQuery(datasourceRequest.getDsList(), query);
            }
            datasourceRequest.setQuery(query);
        }
        try {
            return super.fetchResultField(datasourceRequest);
        } catch (DEException ex) {
            // 跨源冷注册/并发重建窗口：schema 刚被 remove 或尚未 add 完
            if (datasourceRequest == null
                    || !Boolean.TRUE.equals(datasourceRequest.getIsCross())
                    || datasourceRequest.getDsList() == null
                    || !isCalciteSchemaMissing(ex)) {
                throw ex;
            }
            LogUtil.warn("Calcite schema missing during cross preview, re-register and retry once: "
                    + ex.getMessage());
            invalidateRegisteredAliases(datasourceRequest.getDsList());
            ensureSchemasRegistered(datasourceRequest.getDsList());
            return super.fetchResultField(datasourceRequest);
        }
    }

    private boolean containsPlatformDuckdb(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null) {
            return false;
        }
        for (DatasourceSchemaDTO ds : dsMap.values()) {
            if (ds != null && "duckdb".equalsIgnoreCase(ds.getType())
                    && platformBridge.extractPlatformDsId(ds.getConfiguration()) != null) {
                return true;
            }
        }
        return false;
    }

    private void ensureSchemasRegistered(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null || dsMap.isEmpty()) {
            return;
        }
        synchronized (schemaRegisterLock) {
            for (DatasourceSchemaDTO ds : dsMap.values()) {
                if (!platformBridge.isPlatformMappedDatasource(ds.getName(), ds.getConfiguration())) {
                    continue;
                }
                // 方案 A：duckdb 不挂 JDBC，由平台 HTTP 执行
                if ("duckdb".equalsIgnoreCase(ds.getType())) {
                    continue;
                }
                try {
                    // 连接池查找写死 s_a_{dsId}；即使 SQL/config 用物理 schema，注册名也必须是 s_a_
                    String alias = String.format(SQLConstants.SCHEMA, ds.getId());
                    ds.setSchemaAlias(alias);
                    SchemaPlus root = getRootSchema();
                    String wantCatalog = StringUtils.defaultIfBlank(
                            readSchemaFromConfiguration(ds.getConfiguration()), "public");
                    String registered = registeredCatalogByAlias.get(alias);
                    boolean missing = root.getSubSchema(alias) == null;
                    boolean catalogChanged =
                            registered != null && !StringUtils.equals(registered, wantCatalog);
                    // root 已有但本地未跟踪：只认领，禁止 remove 重建（并发 preview 会踩 Object not found）
                    if (!missing && registered == null) {
                        registeredCatalogByAlias.put(alias, wantCatalog);
                        continue;
                    }
                    if (missing || catalogChanged) {
                        LogUtil.info("Register platform schema for cross/preview: alias="
                                + alias + ", dsId=" + ds.getId() + ", name=" + ds.getName()
                                + ", catalog=" + wantCatalog
                                + (catalogChanged ? " (catalog changed from " + registered + ")" : ""));
                        registerPlatformSchemaSync(root, ds);
                    }
                } catch (DEException ex) {
                    throw ex;
                } catch (Exception ex) {
                    LogUtil.error("Platform schema registration failed [" + ds.getName() + "]", ex);
                    DEException.throwException(
                            Translator.get("i18n_check_datasource_connection") + ": " + ex.getMessage());
                }
            }
        }
    }

    /**
     * 仅识别「schema 本身缺失」：Object 's_a_123' not found
     * 排除表不存在：Object 'xxx' not found within 's_a_123'（误重试只会拖慢、掩盖真错误）
     */
    private static boolean isCalciteSchemaMissing(DEException ex) {
        String msg = ex != null ? ex.getMessage() : null;
        if (StringUtils.isBlank(msg)) {
            return false;
        }
        if (msg.contains(" within ")) {
            return false;
        }
        return msg.matches("(?s).*Object\\s+'s_a_\\d+'\\s+not found.*");
    }

    private void invalidateRegisteredAliases(Map<Long, DatasourceSchemaDTO> dsMap) {
        if (dsMap == null || dsMap.isEmpty()) {
            return;
        }
        synchronized (schemaRegisterLock) {
            for (DatasourceSchemaDTO ds : dsMap.values()) {
                if (ds == null || ds.getId() == null) {
                    continue;
                }
                String alias = String.format(SQLConstants.SCHEMA, ds.getId());
                registeredCatalogByAlias.remove(alias);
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

    private void registerPlatformSchemaSync(SchemaPlus rootSchema, DatasourceSchemaDTO ds) {
        String alias = ds.getSchemaAlias();
        BasicDataSource dataSource = new BasicDataSource();
        dataSource.setMaxWaitMillis(5_000);
        dataSource.setTestWhileIdle(true);
        dataSource.setTestOnBorrow(true);
        dataSource.setValidationQueryTimeout(5);
        try {
            DatasourceConfiguration configuration = JsonUtil.parseObject(ds.getConfiguration(), DatasourceConfiguration.class);
            if (configuration == null) {
                DEException.throwException("invalid configuration: " + ds.getName());
            }
            configuration.setUrlType("jdbcUrl");
            if (StringUtils.isBlank(configuration.getJdbcUrl())) {
                DEException.throwException(Translator.get("i18n_check_datasource_connection")
                        + ": empty jdbcUrl [" + ds.getName() + "]");
            }
            configuration.convertJdbcUrl();

            // 以 exec-bridge 下发的 driver/type 为准（勿用 core_datasource 里可能过期的 type）
            String type = resolvePlatformJdbcType(ds, configuration);
            ds.setType(type);

            String driverClass = StringUtils.defaultIfBlank(
                    configuration.getDriver(),
                    JdbcUrlSecurityPolicy.trustedDriverClass(type));
            driverClass = JdbcUrlSecurityPolicy.resolveDriverClass(type, driverClass, null, null);
            String jdbcUrl = JdbcUrlSecurityPolicy.validate(
                    type,
                    driverClass,
                    configuration.getJdbcUrl(),
                    configuration.getExtraParams());

            String catalog;
            if ("pg".equals(type) || "kingbase".equals(type)) {
                catalog = StringUtils.defaultIfBlank(configuration.getSchema(), "public");
                dataSource.setValidationQuery("select 1");
            } else if ("dm".equals(type) || "oracle".equals(type)) {
                catalog = StringUtils.defaultIfBlank(configuration.getSchema(), configuration.getDataBase());
                dataSource.setValidationQuery("SELECT 1 FROM DUAL");
            } else if ("duckdb".equals(type)) {
                catalog = StringUtils.defaultIfBlank(configuration.getSchema(), configuration.getDataBase());
                // 与平台共用 storage.duckdb：查询侧只读，避免占写锁导致表多多读数据失败
                dataSource.addConnectionProperty("duckdb.read_only", "true");
                dataSource.setInitialSize(1);
                dataSource.setMaxTotal(1);
                dataSource.setMinIdle(0);
                dataSource.setMaxIdle(0);
            } else {
                catalog = configuration.getDataBase();
                dataSource.setValidationQuery("select 1");
            }

            if (StringUtils.isNotBlank(configuration.getUsername())) {
                dataSource.setUsername(configuration.getUsername());
            }
            if (StringUtils.isNotBlank(configuration.getPassword())) {
                dataSource.setPassword(configuration.getPassword());
            }
            dataSource.setDefaultQueryTimeout(Math.max(1, configuration.getQueryTimeout()));
            if (!"duckdb".equals(type)) {
                dataSource.setInitialSize(Math.max(1, Math.min(configuration.getInitialPoolSize(), 2)));
                dataSource.setMaxTotal(Math.max(2, Math.min(configuration.getMaxPoolSize(), 8)));
                dataSource.setMinIdle(1);
            }
            // 达梦/金仓等不在 fat-jar 内，从驱动目录（默认 /opt/ai-metric-studio/drivers）加载；
            // BasicDataSource 默认用 AppClassLoader，必须显式挂上 extendedJdbcClassLoader。
            if (extendedJdbcClassLoader != null) {
                dataSource.setDriverClassLoader(extendedJdbcClassLoader);
            } else {
                LogUtil.warn("extendedJdbcClassLoader is null; external JDBC jars under drivers path were not loaded");
            }
            dataSource.setDriverClassName(driverClass);
            dataSource.setUrl(jdbcUrl);
            if (rootSchema.getSubSchema(alias) != null) {
                JdbcSchema existing = rootSchema.getSubSchema(alias).unwrap(JdbcSchema.class);
                if (existing != null && existing.getDataSource() instanceof BasicDataSource basic) {
                    basic.close();
                }
                rootSchema.removeSubSchema(alias);
            }
            Schema schema = JdbcSchema.create(rootSchema, alias, dataSource, null, catalog);
            rootSchema.add(alias, schema);
            registeredCatalogByAlias.put(alias, catalog);
            LogUtil.info("Platform schema registered sync: alias=" + alias + ", ds=" + ds.getName()
                    + ", type=" + type + ", catalog=" + catalog + ", driver=" + driverClass
                    + ", jdbcUrl=" + jdbcUrl);
        } catch (DEException ex) {
            closeQuietly(dataSource);
            throw ex;
        } catch (Exception ex) {
            closeQuietly(dataSource);
            LogUtil.error("Fail to create platform connection sync: " + ds.getName(), ex);
            String detail = ex.getMessage();
            if (detail != null && detail.contains("Cannot load JDBC driver class")) {
                detail = detail + "（请将对应 JDBC jar 放到驱动目录，默认 /opt/ai-metric-studio/drivers，后重启）";
            }
            DEException.throwException(Translator.get("i18n_check_datasource_connection")
                    + ": " + ds.getName() + " - " + detail);
        }
    }

    /**
     * 平台源 JDBC 类型以 bridge 配置为准：driver → configuration.type → ds.type。
     */
    private static String resolvePlatformJdbcType(DatasourceSchemaDTO ds, DatasourceConfiguration configuration) {
        String driver = StringUtils.defaultString(configuration.getDriver());
        if (StringUtils.containsIgnoreCase(driver, "DmDriver") || StringUtils.containsIgnoreCase(driver, "dm.jdbc")) {
            return "dm";
        }
        if (StringUtils.containsIgnoreCase(driver, "kingbase")) {
            return "kingbase";
        }
        if (StringUtils.containsIgnoreCase(driver, "duckdb")) {
            return "duckdb";
        }
        if (StringUtils.containsIgnoreCase(driver, "postgresql.Driver")) {
            return "pg";
        }
        if (StringUtils.containsIgnoreCase(driver, "mysql")) {
            return "mysql";
        }
        if (StringUtils.isNotBlank(configuration.getType())) {
            return configuration.getType().trim().toLowerCase();
        }
        return StringUtils.defaultIfBlank(ds.getType(), "mysql").toLowerCase();
    }

    private static void closeQuietly(BasicDataSource dataSource) {
        try {
            dataSource.close();
        } catch (Exception ignored) {
            // ignore
        }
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

    /** 读 JDBC schema：优先 exec-bridge（库中 configuration 通常只有 platformDsId）。 */
    private String readConfiguredSchema(DatasourceRequest request) {
        Long platformDsId = resolvePlatformDsId(request);
        if (platformDsId != null) {
            try {
                Map<String, Object> bridge = platformHttp.getExecBridge(platformDsId, null);
                if (bridge != null && bridge.get("schema") != null) {
                    String schema = String.valueOf(bridge.get("schema")).trim();
                    if (StringUtils.isNotBlank(schema)) {
                        return schema;
                    }
                }
            } catch (Exception ex) {
                LogUtil.warn("readConfiguredSchema via exec-bridge failed: " + ex.getMessage());
            }
        }
        if (request != null && request.getDatasource() != null) {
            String fromDs = readSchemaFromConfiguration(request.getDatasource().getConfiguration());
            if (StringUtils.isNotBlank(fromDs)) {
                return fromDs;
            }
        }
        if (request != null && request.getDsList() != null) {
            for (DatasourceSchemaDTO ds : request.getDsList().values()) {
                String schema = readSchemaFromConfiguration(ds.getConfiguration());
                if (StringUtils.isNotBlank(schema)) {
                    return schema;
                }
            }
        }
        return null;
    }

    private static String readSchemaFromConfiguration(String configuration) {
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
            // 可选字段解析失败：按「无 schema」处理，不中断预览主流程
            LogUtil.warn("readSchemaFromConfiguration failed: " + ex.getMessage());
            return null;
        }
    }

    /**
     * 平台列表可能仍返回 schema.table；Calcite 侧表为裸名，须剥掉与 configuration.schema 一致的前缀。
     */
    static String stripMatchingSchemaPrefix(String tableName, String configuredSchema) {
        if (StringUtils.isBlank(tableName) || StringUtils.isBlank(configuredSchema)) {
            return tableName;
        }
        String prefix = configuredSchema + ".";
        if (tableName.regionMatches(true, 0, prefix, 0, prefix.length())
                && tableName.length() > prefix.length()) {
            return tableName.substring(prefix.length());
        }
        return tableName;
    }
}
