package io.dataease.fork.publish;

import io.dataease.fork.config.ForkProperties;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

@Component
public class DuckDbMaterializer {

    @FunctionalInterface
    public interface PreviewPageSupplier {
        Map<String, Object> fetch(int start, int count) throws Exception;
    }

    private final ForkProperties properties;

    public DuckDbMaterializer(ForkProperties properties) {
        this.properties = properties;
    }

    public long materializePaged(
            String schema,
            String tableName,
            PreviewPageSupplier pageSupplier,
            int pageSize,
            int maxRows) throws Exception {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        if (maxRows <= 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }

        String stagingTable = tableName + "_ms_staging";
        String jdbcUrl = jdbcUrl();
        long totalRows = 0;
        int offset = 0;
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();

        try (Connection conn = DriverManager.getConnection(jdbcUrl)) {
            conn.setAutoCommit(false);
            Map<String, Object> page = pageSupplier.fetch(offset, pageSize);
            extractColumns(resolveDataBlock(page), page, columnNames, columnTypes);
            if (columnNames.isEmpty()) {
                throw new IllegalStateException("物化失败：预览结果无字段");
            }

            prepareStagingTable(conn, schema, stagingTable, columnNames, columnTypes);
            totalRows += insertRows(conn, schema, stagingTable, columnNames, extractRows(page));
            offset += pageSize;

            while (totalRows < maxRows) {
                List<Map<String, Object>> rows = extractRows(page);
                if (rows.size() < pageSize) {
                    break;
                }
                page = pageSupplier.fetch(offset, pageSize);
                rows = extractRows(page);
                if (rows.isEmpty()) {
                    break;
                }
                totalRows += insertRows(conn, schema, stagingTable, columnNames, rows);
                offset += pageSize;
            }

            promoteStagingTable(conn, schema, tableName, stagingTable);
            conn.commit();
        }
        return totalRows;
    }

    /**
     * UPSERT 物化：目标表不存在则按主键建表后插入；已存在则 INSERT ON CONFLICT DO UPDATE。
     */
    public long materializeUpsertPaged(
            String schema,
            String tableName,
            List<String> pkColumns,
            PreviewPageSupplier pageSupplier,
            int pageSize,
            int maxRows) throws Exception {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        if (maxRows <= 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        if (pkColumns == null || pkColumns.isEmpty()) {
            throw new IllegalArgumentException("UPSERT 主键不能为空");
        }

        List<String> sanitizedPks = pkColumns.stream().map(this::sanitizeIdentifier).distinct().toList();
        String jdbcUrl = jdbcUrl();
        long totalRows = 0;
        int offset = 0;
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();

        try (Connection conn = DriverManager.getConnection(jdbcUrl)) {
            conn.setAutoCommit(false);
            Map<String, Object> page = pageSupplier.fetch(offset, pageSize);
            extractColumns(resolveDataBlock(page), page, columnNames, columnTypes);
            if (columnNames.isEmpty()) {
                throw new IllegalStateException("物化失败：预览结果无字段");
            }
            for (String pk : sanitizedPks) {
                if (!columnNames.contains(pk)) {
                    throw new IllegalStateException("UPSERT 主键列不在物化结果中: " + pk);
                }
            }

            ensureUpsertTargetTable(conn, schema, tableName, columnNames, columnTypes, sanitizedPks);
            totalRows += upsertRows(conn, schema, tableName, columnNames, sanitizedPks, extractRows(page));
            offset += pageSize;

            while (totalRows < maxRows) {
                List<Map<String, Object>> rows = extractRows(page);
                if (rows.size() < pageSize) {
                    break;
                }
                page = pageSupplier.fetch(offset, pageSize);
                rows = extractRows(page);
                if (rows.isEmpty()) {
                    break;
                }
                totalRows += upsertRows(conn, schema, tableName, columnNames, sanitizedPks, rows);
                offset += pageSize;
            }

            conn.commit();
        }
        return totalRows;
    }

    private void ensureUpsertTargetTable(
            Connection conn,
            String schema,
            String tableName,
            List<String> columnNames,
            List<String> columnTypes,
            List<String> pkColumns) throws Exception {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + schema + "\"");
            boolean exists = false;
            try (var rs = stmt.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '"
                            + schema.replace("'", "''")
                            + "' AND table_name = '"
                            + tableName.replace("'", "''")
                            + "'")) {
                if (rs.next()) {
                    exists = rs.getInt(1) > 0;
                }
            }
            if (exists) {
                return;
            }
            StringBuilder ddl = new StringBuilder("CREATE TABLE \"")
                    .append(schema)
                    .append("\".\"")
                    .append(tableName)
                    .append("\" (");
            for (int i = 0; i < columnNames.size(); i++) {
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append("\"").append(columnNames.get(i)).append("\" ").append(columnTypes.get(i));
            }
            ddl.append(", PRIMARY KEY (");
            for (int i = 0; i < pkColumns.size(); i++) {
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append("\"").append(pkColumns.get(i)).append("\"");
            }
            ddl.append("))");
            stmt.execute(ddl.toString());
        }
    }

    private long upsertRows(
            Connection conn,
            String schema,
            String tableName,
            List<String> columnNames,
            List<String> pkColumns,
            List<Map<String, Object>> rowMaps) throws Exception {
        if (rowMaps.isEmpty()) {
            return 0L;
        }
        String cols = columnNames.stream().map(c -> "\"" + c + "\"").reduce((a, b) -> a + ", " + b).orElse("");
        String placeholders = String.join(", ", columnNames.stream().map(c -> "?").toList());
        String conflict = pkColumns.stream().map(c -> "\"" + c + "\"").reduce((a, b) -> a + ", " + b).orElse("");
        List<String> nonPk = columnNames.stream().filter(c -> !pkColumns.contains(c)).toList();
        StringBuilder sql = new StringBuilder("INSERT INTO \"")
                .append(schema)
                .append("\".\"")
                .append(tableName)
                .append("\" (")
                .append(cols)
                .append(") VALUES (")
                .append(placeholders)
                .append(") ON CONFLICT (")
                .append(conflict)
                .append(") DO ");
        if (nonPk.isEmpty()) {
            sql.append("NOTHING");
        } else {
            sql.append("UPDATE SET ");
            for (int i = 0; i < nonPk.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                String c = nonPk.get(i);
                sql.append("\"").append(c).append("\" = excluded.\"").append(c).append("\"");
            }
        }

        int batchSize = Math.max(1, properties.getMaterializeInsertBatchSize());
        long written = 0;
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            int pending = 0;
            for (Map<String, Object> row : rowMaps) {
                for (int i = 0; i < columnNames.size(); i++) {
                    ps.setObject(i + 1, row.get(columnNames.get(i)));
                }
                ps.addBatch();
                pending++;
                if (pending >= batchSize) {
                    ps.executeBatch();
                    written += pending;
                    pending = 0;
                }
            }
            if (pending > 0) {
                ps.executeBatch();
                written += pending;
            }
        }
        return written;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> resolveDataBlock(Map<String, Object> previewResult) {
        if (previewResult.get("data") instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return previewResult;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractRows(Map<String, Object> previewResult) {
        Map<String, Object> dataBlock = resolveDataBlock(previewResult);
        List<Map<String, Object>> rowMaps = new ArrayList<>();
        Object rawRows = dataBlock.get("data");
        if (rawRows instanceof List<?> list) {
            for (Object row : list) {
                if (row instanceof Map<?, ?> rowMap) {
                    rowMaps.add((Map<String, Object>) rowMap);
                }
            }
        }
        return rowMaps;
    }

    private void prepareStagingTable(
            Connection conn, String schema, String stagingTable, List<String> columnNames, List<String> columnTypes)
            throws Exception {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + schema + "\"");
            stmt.execute("DROP TABLE IF EXISTS \"" + schema + "\".\"" + stagingTable + "\"");
            StringBuilder ddl = new StringBuilder("CREATE TABLE \"")
                    .append(schema)
                    .append("\".\"")
                    .append(stagingTable)
                    .append("\" (");
            for (int i = 0; i < columnNames.size(); i++) {
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append("\"").append(columnNames.get(i)).append("\" ").append(columnTypes.get(i));
            }
            ddl.append(')');
            stmt.execute(ddl.toString());
        }
    }

    private long insertRows(
            Connection conn,
            String schema,
            String tableName,
            List<String> columnNames,
            List<Map<String, Object>> rowMaps) throws Exception {
        if (rowMaps.isEmpty()) {
            return 0L;
        }

        StringBuilder insert = new StringBuilder("INSERT INTO \"")
                .append(schema)
                .append("\".\"")
                .append(tableName)
                .append("\" (");
        insert.append(columnNames.stream().map(c -> "\"" + c + "\"").reduce((a, b) -> a + ", " + b).orElse(""));
        insert.append(") VALUES (");
        insert.append(String.join(", ", columnNames.stream().map(c -> "?").toList()));
        insert.append(')');

        int batchSize = Math.max(1, properties.getMaterializeInsertBatchSize());
        long inserted = 0;
        try (PreparedStatement ps = conn.prepareStatement(insert.toString())) {
            int pending = 0;
            for (Map<String, Object> row : rowMaps) {
                for (int i = 0; i < columnNames.size(); i++) {
                    ps.setObject(i + 1, row.get(columnNames.get(i)));
                }
                ps.addBatch();
                pending++;
                if (pending >= batchSize) {
                    ps.executeBatch();
                    inserted += pending;
                    pending = 0;
                }
            }
            if (pending > 0) {
                ps.executeBatch();
                inserted += pending;
            }
        }
        return inserted;
    }

    private void promoteStagingTable(Connection conn, String schema, String tableName, String stagingTable)
            throws Exception {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS \"" + schema + "\".\"" + tableName + "\"");
            stmt.execute("ALTER TABLE \"" + schema + "\".\"" + stagingTable + "\" RENAME TO \"" + tableName + "\"");
        }
    }

    @SuppressWarnings("unchecked")
    private void extractColumns(
            Map<String, Object> dataBlock,
            Map<String, Object> previewResult,
            List<String> columnNames,
            List<String> columnTypes) {
        Object fieldsObj = dataBlock.get("fields");
        if (fieldsObj == null) {
            fieldsObj = previewResult.get("allFields");
        }
        if (!(fieldsObj instanceof List<?> fields)) {
            return;
        }
        for (Object item : fields) {
            if (item instanceof Map<?, ?> field) {
                String name = mapFieldValue(field, "dataeaseName", "name");
                columnNames.add(sanitizeIdentifier(name));
                columnTypes.add(mapType(mapFieldValue(field, "deType", "type")));
            } else {
                try {
                    var getterName = item.getClass().getMethod("getDataeaseName");
                    var getterType = item.getClass().getMethod("getDeType");
                    String name = String.valueOf(getterName.invoke(item));
                    columnNames.add(sanitizeIdentifier(name));
                    columnTypes.add(mapType(String.valueOf(getterType.invoke(item))));
                } catch (ReflectiveOperationException ignored) {
                    // skip unknown field type
                }
            }
        }
    }

    public void dropTable(String schema, String tableName) throws Exception {
        try (Connection conn = DriverManager.getConnection(jdbcUrl());
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS \"" + schema + "\".\"" + tableName + "\"");
            stmt.execute("DROP TABLE IF EXISTS \"" + schema + "\".\"" + tableName + "_ms_staging\"");
        }
    }

    private String jdbcUrl() {
        return "jdbc:duckdb:" + properties.getDuckdbPath();
    }

    private String sanitizeIdentifier(String name) {
        String cleaned = StringUtils.defaultIfBlank(name, "col").replaceAll("[^a-zA-Z0-9_]", "_");
        if (Character.isDigit(cleaned.charAt(0))) {
            cleaned = "c_" + cleaned;
        }
        return cleaned;
    }

    private String mapType(String type) {
        if (StringUtils.isBlank(type)) {
            return "VARCHAR";
        }
        return switch (type.toLowerCase()) {
            case "2", "3", "int", "integer", "long" -> "BIGINT";
            case "4", "float", "double", "decimal", "numeric" -> "DOUBLE";
            case "1", "date", "datetime", "timestamp" -> "TIMESTAMP";
            default -> "VARCHAR";
        };
    }

    /** 平台「编辑表结构」展示用类型（与表多多 Select 选项对齐） */
    private String mapDisplayType(String type) {
        if (StringUtils.isBlank(type) || "null".equalsIgnoreCase(type)) {
            return "文本";
        }
        // 已是展示文案则原样返回（勿与 deType 分支重复 case）
        if ("文本".equals(type)
                || "整数".equals(type)
                || "小数".equals(type)
                || "布尔值".equals(type)
                || "时间".equals(type)) {
            return type;
        }
        return switch (type.toLowerCase()) {
            case "2", "3", "int", "integer", "long", "bigint" -> "整数";
            case "4", "float", "double", "decimal", "numeric" -> "小数";
            case "1", "date", "datetime", "timestamp", "time" -> "时间";
            case "5", "bool", "boolean" -> "布尔值";
            default -> "文本";
        };
    }

    /**
     * 仅建空表（绑定主题库）：不写入行，供保存策略快速登记；真正拉数交给立即同步 / cron。
     */
    public void ensureEmptyTable(String schema, String tableName, Map<String, Object> preview) throws Exception {
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();
        extractColumns(resolveDataBlock(preview), preview, columnNames, columnTypes);
        if (columnNames.isEmpty()) {
            throw new IllegalStateException("绑定失败：预览结果无字段");
        }
        String jdbcUrl = jdbcUrl();
        try (Connection conn = DriverManager.getConnection(jdbcUrl);
                Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + schema + "\"");
            stmt.execute("DROP TABLE IF EXISTS \"" + schema + "\".\"" + tableName + "\"");
            StringBuilder ddl = new StringBuilder("CREATE TABLE \"")
                    .append(schema)
                    .append("\".\"")
                    .append(tableName)
                    .append("\" (");
            for (int i = 0; i < columnNames.size(); i++) {
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append("\"").append(columnNames.get(i)).append("\" ").append(columnTypes.get(i));
            }
            ddl.append(')');
            stmt.execute(ddl.toString());
        }
    }

    public List<Map<String, Object>> toFieldPayload(Map<String, Object> previewData) {
        List<Map<String, Object>> result = new ArrayList<>();
        Map<String, Object> dataBlock = resolveDataBlock(previewData);
        Object fieldsObj = dataBlock.get("fields");
        if (fieldsObj == null) {
            fieldsObj = previewData.get("allFields");
        }
        if (!(fieldsObj instanceof List<?> fields)) {
            return result;
        }
        for (Object item : fields) {
            String physicalName = null;
            String displayName = null;
            String dataType = null;
            if (item instanceof Map<?, ?> field) {
                physicalName = mapFieldValue(field, "dataeaseName", "name");
                Object desc = field.get("name");
                if (desc == null || StringUtils.isBlank(String.valueOf(desc))) {
                    desc = field.get("originName");
                }
                displayName = desc == null ? null : String.valueOf(desc);
                dataType = mapFieldValue(field, "deType", "type");
            } else {
                try {
                    Object deName = item.getClass().getMethod("getDataeaseName").invoke(item);
                    Object name = item.getClass().getMethod("getName").invoke(item);
                    Object origin = null;
                    try {
                        origin = item.getClass().getMethod("getOriginName").invoke(item);
                    } catch (NoSuchMethodException ignored) {
                        // optional
                    }
                    Object deType = item.getClass().getMethod("getDeType").invoke(item);
                    physicalName = deName != null ? String.valueOf(deName) : null;
                    if (StringUtils.isBlank(physicalName) || "null".equalsIgnoreCase(physicalName)) {
                        physicalName = name != null ? String.valueOf(name) : null;
                    }
                    displayName = name != null ? String.valueOf(name) : null;
                    if (StringUtils.isBlank(displayName) || "null".equalsIgnoreCase(displayName)) {
                        displayName = origin != null ? String.valueOf(origin) : physicalName;
                    }
                    dataType = deType != null ? String.valueOf(deType) : null;
                } catch (ReflectiveOperationException ignored) {
                    continue;
                }
            }
            if (StringUtils.isBlank(physicalName) || "null".equalsIgnoreCase(physicalName)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", sanitizeIdentifier(physicalName));
            // 平台表结构展示用中文类型；勿直接传 deType 数字（会显示成「0」）
            row.put("data_type", mapDisplayType(dataType));
            row.put(
                    "description",
                    StringUtils.isNotBlank(displayName) && !"null".equalsIgnoreCase(displayName)
                            ? displayName
                            : physicalName);
            // 主题库「是否启用」复用 is_required，新登记字段默认启用
            row.put("is_required", true);
            result.add(row);
        }
        return result;
    }

    private static String mapFieldValue(Map<?, ?> field, String primaryKey, String fallbackKey) {
        Object value = field.get(primaryKey);
        if (value == null) {
            value = field.get(fallbackKey);
        }
        return String.valueOf(value);
    }
}
