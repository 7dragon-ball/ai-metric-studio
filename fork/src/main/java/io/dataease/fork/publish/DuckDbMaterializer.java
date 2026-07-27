package io.dataease.fork.publish;

import io.dataease.fork.platform.PlatformHttpClient;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * 主题库物化编排：源数据仍由 Metric 分页预览拉取，DuckDB 写入一律经平台 Inner API，
 * 避免与平台争用共享 storage.duckdb 写锁。
 *
 * <p>物理列名与数据集展示名对齐（表多多风格）：优先 field.name，空则 originName；
 * 预览行 key 仍为 dataeaseName，写入前映射到物理列名。
 */
@Component
public class DuckDbMaterializer {

    @FunctionalInterface
    public interface PreviewPageSupplier {
        Map<String, Object> fetch(int start, int count) throws Exception;
    }

    /** 与表多多 SQLIdentifierNormalizer 对齐的非法字符（保留中文与常见标点） */
    private static final Pattern INVALID_IDENT_CHARS = Pattern.compile(
            "[^a-zA-Z0-9_\\u4e00-\\u9fa5、，：；！？。:;\\-+()（）【】《》“”‘’!@#$%^&*\\[\\]=~/]");

    private static final Set<String> RESERVED_KEYWORDS = Set.of(
            "select", "from", "where", "insert", "update", "delete", "create", "drop",
            "alter", "table", "index", "view", "database", "schema", "column", "as",
            "on", "join", "left", "right", "inner", "outer", "and", "or", "not",
            "in", "is", "null", "true", "false", "like", "between", "case", "when",
            "then", "else", "end", "group", "by", "order", "having", "limit", "offset",
            "union", "all", "distinct", "asc", "desc", "primary", "key", "foreign",
            "references", "constraint", "default", "unique", "check", "cascade",
            "restrict", "set", "values", "into", "returning", "with", "recursive",
            "exists", "any", "some", "cross", "natural", "full", "using");

    private static final int MAX_IDENT_LEN = 63;

    private final PlatformHttpClient platformHttp;

    public DuckDbMaterializer(PlatformHttpClient platformHttp) {
        this.platformHttp = platformHttp;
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
        long totalRows = 0;
        int offset = 0;
        List<MaterializeColumn> columns = new ArrayList<>();
        boolean begun = false;

        try {
            Map<String, Object> page = pageSupplier.fetch(offset, pageSize);
            columns = extractColumns(resolveDataBlock(page), page);
            if (columns.isEmpty()) {
                throw new IllegalStateException("物化失败：预览结果无字段");
            }

            platformHttp.materializeBegin(schema, tableName, toColumnPayload(columns));
            begun = true;
            totalRows += appendViaPlatform(schema, stagingTable, columns, extractRows(page));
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
                totalRows += appendViaPlatform(schema, stagingTable, columns, rows);
                offset += pageSize;
            }

            platformHttp.materializePromote(schema, tableName, stagingTable);
            begun = false;
        } catch (Exception ex) {
            if (begun) {
                try {
                    platformHttp.materializeAbort(schema, stagingTable);
                } catch (Exception abortEx) {
                    ex.addSuppressed(abortEx);
                }
            }
            throw ex;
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

        long totalRows = 0;
        int offset = 0;

        Map<String, Object> page = pageSupplier.fetch(offset, pageSize);
        List<MaterializeColumn> columns = extractColumns(resolveDataBlock(page), page);
        if (columns.isEmpty()) {
            throw new IllegalStateException("物化失败：预览结果无字段");
        }
        List<String> resolvedPks = resolvePkColumns(pkColumns, columns);
        for (String pk : resolvedPks) {
            if (columns.stream().noneMatch(c -> c.physicalName.equals(pk))) {
                throw new IllegalStateException("UPSERT 主键列不在物化结果中: " + pk);
            }
        }

        List<Map<String, Object>> columnPayload = toColumnPayload(columns);
        totalRows += upsertViaPlatform(schema, tableName, columnPayload, resolvedPks, remapRows(columns, extractRows(page)));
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
            totalRows += upsertViaPlatform(schema, tableName, columnPayload, resolvedPks, remapRows(columns, rows));
            offset += pageSize;
        }
        return totalRows;
    }

    private long appendViaPlatform(
            String schema, String stagingTable, List<MaterializeColumn> columns, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return 0L;
        }
        List<String> columnNames = columns.stream().map(c -> c.physicalName).toList();
        Map<String, Object> resp =
                platformHttp.materializeAppend(schema, stagingTable, columnNames, remapRows(columns, rows));
        Object appended = resp.get("appended");
        if (appended instanceof Number number) {
            return number.longValue();
        }
        return rows.size();
    }

    private long upsertViaPlatform(
            String schema,
            String tableName,
            List<Map<String, Object>> columns,
            List<String> pkColumns,
            List<Map<String, Object>> rows) {
        // 空页也要打到平台：首次用于 ensure 目标表（PRIMARY KEY）
        Map<String, Object> resp =
                platformHttp.materializeUpsert(schema, tableName, columns, pkColumns, rows);
        Object upserted = resp.get("upserted");
        if (upserted instanceof Number number) {
            return number.longValue();
        }
        return rows.size();
    }

    private static List<Map<String, Object>> toColumnPayload(List<MaterializeColumn> columns) {
        List<Map<String, Object>> out = new ArrayList<>(columns.size());
        for (MaterializeColumn col : columns) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", col.physicalName);
            row.put("data_type", col.dataType);
            out.add(row);
        }
        return out;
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

    private List<Map<String, Object>> remapRows(List<MaterializeColumn> columns, List<Map<String, Object>> rows) {
        List<Map<String, Object>> remapped = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> next = new LinkedHashMap<>();
            for (MaterializeColumn col : columns) {
                Object value = row.get(col.sourceKey);
                if (value == null && !col.sourceKey.equals(col.physicalName)) {
                    value = row.get(col.physicalName);
                }
                if (value == null && StringUtils.isNotBlank(col.originName)) {
                    value = row.get(col.originName);
                }
                next.put(col.physicalName, value);
            }
            remapped.add(next);
        }
        return remapped;
    }

    @SuppressWarnings("unchecked")
    private List<MaterializeColumn> extractColumns(Map<String, Object> dataBlock, Map<String, Object> previewResult) {
        Object fieldsObj = dataBlock.get("fields");
        if (fieldsObj == null) {
            fieldsObj = previewResult.get("allFields");
        }
        if (!(fieldsObj instanceof List<?> fields)) {
            return List.of();
        }
        List<MaterializeColumn> columns = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        for (Object item : fields) {
            String sourceKey = null;
            String displayName = null;
            String originName = null;
            String dataType = null;
            if (item instanceof Map<?, ?> field) {
                sourceKey = firstNonBlank(
                        mapFieldValue(field, "dataeaseName"),
                        mapFieldValue(field, "originName"),
                        mapFieldValue(field, "name"));
                displayName = firstNonBlank(mapFieldValue(field, "name"), mapFieldValue(field, "originName"));
                originName = mapFieldValue(field, "originName");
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
                    sourceKey = firstNonBlank(str(deName), str(origin), str(name));
                    displayName = firstNonBlank(str(name), str(origin));
                    originName = str(origin);
                    dataType = str(deType);
                } catch (ReflectiveOperationException ignored) {
                    continue;
                }
            }
            if (StringUtils.isBlank(sourceKey)) {
                continue;
            }
            String physical = uniqueIdentifier(displayName, usedNames);
            columns.add(new MaterializeColumn(sourceKey, physical, originName, mapType(dataType)));
        }
        return columns;
    }

    /**
     * 解析 UPSERT 主键：支持新规则展示名，以及历史配置里的 dataeaseName / originName。
     */
    private List<String> resolvePkColumns(List<String> pkColumns, List<MaterializeColumn> columns) {
        List<String> resolved = new ArrayList<>();
        for (String raw : pkColumns) {
            if (StringUtils.isBlank(raw)) {
                continue;
            }
            String matched = null;
            for (MaterializeColumn col : columns) {
                if (raw.equals(col.physicalName)
                        || raw.equals(col.sourceKey)
                        || raw.equals(col.originName)
                        || normalizeIdentifier(raw).equals(col.physicalName)) {
                    matched = col.physicalName;
                    break;
                }
            }
            if (matched == null) {
                matched = normalizeIdentifier(raw);
            }
            if (!resolved.contains(matched)) {
                resolved.add(matched);
            }
        }
        return resolved;
    }

    public void dropTable(String schema, String tableName) {
        platformHttp.materializeDropTable(schema, tableName);
    }

    /**
     * 对齐表多多：保留中文与常见标点；空白/非法字符→_；保留字加前缀；最长 63。
     */
    String normalizeIdentifier(String name) {
        String stripped = StringUtils.defaultIfBlank(name, "col").trim();
        if (StringUtils.isBlank(stripped) || "null".equalsIgnoreCase(stripped)) {
            stripped = "col";
        }
        String normalized = stripped.replaceAll("\\s+", "_");
        normalized = INVALID_IDENT_CHARS.matcher(normalized).replaceAll("_");
        if (StringUtils.isBlank(normalized)) {
            normalized = "col";
        }
        if (RESERVED_KEYWORDS.contains(normalized.toLowerCase(Locale.ROOT))) {
            normalized = "field_" + normalized;
        }
        if (Character.isDigit(normalized.charAt(0))) {
            normalized = "c_" + normalized;
        }
        if (normalized.length() > MAX_IDENT_LEN) {
            normalized = normalized.substring(0, MAX_IDENT_LEN);
        }
        return normalized;
    }

    private String uniqueIdentifier(String raw, Set<String> used) {
        String base = normalizeIdentifier(raw);
        String candidate = base;
        int i = 2;
        while (used.contains(candidate)) {
            String suffix = "_" + i++;
            int keep = Math.max(1, MAX_IDENT_LEN - suffix.length());
            candidate = base.substring(0, Math.min(base.length(), keep)) + suffix;
        }
        used.add(candidate);
        return candidate;
    }

    /**
     * DuckDB DDL 类型。对齐 DataEase deType：0文本 1时间 2整型 3浮点 4布尔。
     * 也兼容平台下发的原始类型名（如 DECIMAL(15, 2)）。
     */
    private String mapType(String type) {
        if (StringUtils.isBlank(type) || "null".equalsIgnoreCase(type)) {
            return "VARCHAR";
        }
        String t = type.toLowerCase(Locale.ROOT);
        return switch (t) {
            case "2", "int", "integer", "long", "bigint" -> "BIGINT";
            case "3", "float", "double", "decimal", "numeric" -> "DOUBLE";
            case "4", "bool", "boolean", "bit" -> "BOOLEAN";
            case "1", "date", "datetime", "timestamp", "time" -> "TIMESTAMP";
            case "0", "char", "varchar", "text", "string" -> "VARCHAR";
            default -> {
                if (t.contains("decimal") || t.contains("numeric") || t.contains("double")
                        || t.contains("float") || t.contains("money") || t.contains("real")) {
                    yield "DOUBLE";
                }
                if (t.contains("int") || t.contains("bigint") || t.contains("serial")) {
                    yield "BIGINT";
                }
                if (t.contains("timestamp") || t.contains("datetime") || t.contains("date")
                        || t.contains("time")) {
                    yield "TIMESTAMP";
                }
                if (t.contains("bool") || t.contains("bit")) {
                    yield "BOOLEAN";
                }
                yield "VARCHAR";
            }
        };
    }

    /** 平台「编辑表结构」展示用类型（与表多多 Select / DataEase deType 对齐） */
    private String mapDisplayType(String type) {
        if (StringUtils.isBlank(type) || "null".equalsIgnoreCase(type)) {
            return "文本";
        }
        if ("文本".equals(type) || "整数".equals(type) || "小数".equals(type)
                || "时间".equals(type) || "布尔值".equals(type)) {
            return type;
        }
        String t = type.toLowerCase(Locale.ROOT);
        return switch (t) {
            case "2", "int", "integer", "long", "bigint" -> "整数";
            case "3", "float", "double", "decimal", "numeric" -> "小数";
            case "1", "date", "datetime", "timestamp", "time" -> "时间";
            case "4", "5", "bool", "boolean", "bit" -> "布尔值";
            case "0", "char", "varchar", "text", "string" -> "文本";
            default -> {
                if (t.contains("decimal") || t.contains("numeric") || t.contains("double")
                        || t.contains("float") || t.contains("money") || t.contains("real")) {
                    yield "小数";
                }
                if (t.contains("int") || t.contains("bigint") || t.contains("serial")) {
                    yield "整数";
                }
                if (t.contains("timestamp") || t.contains("datetime") || t.contains("date")
                        || t.contains("time")) {
                    yield "时间";
                }
                if (t.contains("bool") || t.contains("bit")) {
                    yield "布尔值";
                }
                yield "文本";
            }
        };
    }

    /**
     * 仅建空表（绑定主题库）：不写入行，供保存策略快速登记；真正拉数交给立即同步 / cron。
     */
    public void ensureEmptyTable(String schema, String tableName, Map<String, Object> preview) {
        List<MaterializeColumn> columns = extractColumns(resolveDataBlock(preview), preview);
        if (columns.isEmpty()) {
            throw new IllegalStateException("绑定失败：预览结果无字段");
        }
        platformHttp.materializeEnsureTable(schema, tableName, toColumnPayload(columns));
    }

    public List<Map<String, Object>> toFieldPayload(Map<String, Object> previewData) {
        List<Map<String, Object>> result = new ArrayList<>();
        List<MaterializeColumn> columns = extractColumns(resolveDataBlock(previewData), previewData);
        Map<String, Object> dataBlock = resolveDataBlock(previewData);
        Object fieldsObj = dataBlock.get("fields");
        if (fieldsObj == null) {
            fieldsObj = previewData.get("allFields");
        }
        List<?> fields = fieldsObj instanceof List<?> list ? list : List.of();
        for (int i = 0; i < columns.size(); i++) {
            MaterializeColumn col = columns.get(i);
            String dataType = null;
            String displayName = col.physicalName;
            if (i < fields.size()) {
                Object item = fields.get(i);
                if (item instanceof Map<?, ?> field) {
                    dataType = mapFieldValue(field, "deType", "type");
                    displayName = firstNonBlank(mapFieldValue(field, "name"), mapFieldValue(field, "originName"), col.physicalName);
                } else {
                    try {
                        Object name = item.getClass().getMethod("getName").invoke(item);
                        Object deType = item.getClass().getMethod("getDeType").invoke(item);
                        displayName = firstNonBlank(str(name), col.physicalName);
                        dataType = str(deType);
                    } catch (ReflectiveOperationException ignored) {
                        // keep defaults
                    }
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", col.physicalName);
            row.put("data_type", mapDisplayType(dataType));
            row.put("description", displayName);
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
        return value == null ? null : String.valueOf(value);
    }

    private static String mapFieldValue(Map<?, ?> field, String key) {
        Object value = field.get(key);
        return value == null ? null : String.valueOf(value);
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

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private record MaterializeColumn(
            String sourceKey, String physicalName, String originName, String dataType) {}
}
