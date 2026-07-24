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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
    private final PlatformDatasourceBridge platformBridge;
    private final PlatformHttpClient platformHttp;
    /** alias → 已注册的 JDBC catalog(schema)，变化时强制重建连接池 */
    private final ConcurrentHashMap<String, String> registeredCatalogByAlias = new ConcurrentHashMap<>();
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
        // 自定义 SQL：仅带 query、无物理表名，走 Calcite 执行 LIMIT 0 解析字段
        if (StringUtils.isBlank(tableName)) {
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
        // 跨源：基类 rebuildSQL 直接 return sql，不进 transSqlDialect，须在此注册
        if (crossDs) {
            ensureSchemasRegistered(dsMap);
        }
        String rebuilt = super.rebuildSQL(sql, sqlMeta, crossDs, dsMap);
        return rewriteDuckdbDisplayNames(dsMap, rebuilt);
    }

    @Override
    public Map<String, Object> jdbcFetchResultField(DatasourceRequest datasourceRequest) throws DEException {
        ensureDatasourceSchema(datasourceRequest);
        if (datasourceRequest != null) {
            datasourceRequest.setQuery(
                    rewriteDuckdbDisplayNames(datasourceRequest.getDsList(), datasourceRequest.getQuery()));
        }
        return super.jdbcFetchResultField(datasourceRequest);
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
            // 长名优先，避免短展示名误伤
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

    /** 对齐平台 _replace_display_name_to_table_name：保留原引号，仅替换标识符。 */
    static String replaceDisplayTableToken(String sql, String displayName, String physicalName) {
        if (StringUtils.isAnyBlank(sql, displayName, physicalName)) {
            return sql;
        }
        String quoted = java.util.regex.Pattern.quote(displayName);
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "(?<![\\w\\u4e00-\\u9fff])([\"'`]?)" + quoted + "\\1(?![\\w\\u4e00-\\u9fff])");
        return pattern.matcher(sql).replaceAll("$1" + java.util.regex.Matcher.quoteReplacement(physicalName) + "$1");
    }

    /**
     * 单源预览走三参。平台源不能走基类 getConnection（Illegal jdbcUrl），
     * 但仍须做方言转换：否则保留 MySQL 反引号发给达梦/金仓会 Syntax error。
     */
    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap, boolean forSqlbot) throws DEException {
        platformBridge.resolveExecBridgeConfigs(dsMap);
        if (!containsPlatformDatasource(dsMap)) {
            return super.transSqlDialect(sql, dsMap, forSqlbot);
        }
        ensureSchemasRegistered(dsMap);
        return convertDialectWithoutJdbc(sql, dsMap);
    }

    /** 必须重写：否则会落到 CalciteProvider 两参实现（连池），绕过上面的三参平台逻辑。 */
    @Override
    public String transSqlDialect(String sql, Map<Long, DatasourceSchemaDTO> dsMap) throws DEException {
        return transSqlDialect(sql, dsMap, false);
    }

    /**
     * 达梦/金仓按 compatMode 选方言（默认 dm=none→Oracle 方言近似、kingbase=oracle）；
     * DuckDB 必须用双引号标识符（PG 方言）：反引号会报 syntax error at or near "."。
     */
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
            // none / oracle：达梦无兼容与 Oracle 兼容均用 Oracle 方言做 Calcite 转换
            default ->
                    new OracleSqlDialect(
                            OracleSqlDialect.DEFAULT_CONTEXT,
                            coreDatasource == null ? null : coreDatasource.getDsVersion());
        };
    }

    /**
     * 不建 JDBC 连接，仅按类型做 Calcite → 目标方言转换（达梦/金仓见 {@link #getDialect}）。
     */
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

    @Override
    public Map<String, Object> fetchResultField(DatasourceRequest datasourceRequest) throws DEException {
        // 跨源走父类直连 Calcite，不会进 jdbcFetchResultField；须先把 dsMap 内所有平台源 schema 注册上
        if (datasourceRequest != null && datasourceRequest.getDsList() != null && !datasourceRequest.getDsList().isEmpty()) {
            platformBridge.resolveExecBridgeConfigs(datasourceRequest.getDsList());
            ensureSchemasRegistered(datasourceRequest.getDsList());
            datasourceRequest.setQuery(
                    rewriteDuckdbDisplayNames(datasourceRequest.getDsList(), datasourceRequest.getQuery()));
        }
        return super.fetchResultField(datasourceRequest);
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
                SchemaPlus root = getRootSchema();
                String alias = ds.getSchemaAlias();
                String wantCatalog = StringUtils.defaultIfBlank(readSchemaFromConfiguration(ds.getConfiguration()), "public");
                String registered = registeredCatalogByAlias.get(alias);
                boolean missing = root.getSubSchema(alias) == null;
                boolean catalogChanged = registered != null && !StringUtils.equals(registered, wantCatalog);
                boolean untracked = !missing && registered == null;
                if (missing || catalogChanged || untracked) {
                    // 父类 buildSchema 走线程池且吞异常；catalog 变化时也须重建（金仓多 schema）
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
            dataSource.setInitialSize(Math.max(1, Math.min(configuration.getInitialPoolSize(), 2)));
            dataSource.setMaxTotal(Math.max(2, Math.min(configuration.getMaxPoolSize(), 8)));
            dataSource.setMinIdle(1);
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
