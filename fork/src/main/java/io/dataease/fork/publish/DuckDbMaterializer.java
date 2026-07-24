package io.dataease.fork.publish;

import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.platform.PlatformHttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * 主题库物化编排：源数据仍由 Metric 分页预览拉取，DuckDB 写入一律经平台 Inner API，
 * 避免与平台争用共享 storage.duckdb 写锁。
 */
@Component
public class DuckDbMaterializer {

    @FunctionalInterface
    public interface PreviewPageSupplier {
        Map<String, Object> fetch(int start, int count) throws Exception;
    }

    private final ForkProperties properties;
    private final PlatformHttpClient platformHttp;

    public DuckDbMaterializer(ForkProperties properties, PlatformHttpClient platformHttp) {
        this.properties = properties;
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
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();
        boolean begun = false;

        try {
            Map<String, Object> page = pageSupplier.fetch(offset, pageSize);
            extractColumns(resolveDataBlock(page), page, columnNames, columnTypes);
            if (columnNames.isEmpty()) {
                throw new IllegalStateException("物化失败：预览结果无字段");
            }

            platformHttp.materializeBegin(schema, tableName, toColumnPayload(columnNames, columnTypes));
            begun = true;
            totalRows += appendViaPlatform(schema, stagingTable, columnNames, extractRows(page));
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
                totalRows += appendViaPlatform(schema, stagingTable, columnNames, rows);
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

        List<String> sanitizedPks = pkColumns.stream().map(this::sanitizeIdentifier).distinct().toList();
        long totalRows = 0;
        int offset = 0;
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();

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

        List<Map<String, Object>> columnPayload = toColumnPayload(columnNames, columnTypes);
        totalRows += upsertViaPlatform(schema, tableName, columnPayload, sanitizedPks, extractRows(page));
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
            totalRows += upsertViaPlatform(schema, tableName, columnPayload, sanitizedPks, rows);
            offset += pageSize;
        }
        return totalRows;
    }

    private long appendViaPlatform(
            String schema, String stagingTable, List<String> columnNames, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return 0L;
        }
        Map<String, Object> resp = platformHttp.materializeAppend(schema, stagingTable, columnNames, rows);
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

    private static List<Map<String, Object>> toColumnPayload(List<String> names, List<String> types) {
        List<Map<String, Object>> out = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("name", names.get(i));
            col.put("data_type", types.get(i));
            out.add(col);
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

    public void dropTable(String schema, String tableName) {
        platformHttp.materializeDropTable(schema, tableName);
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
        return switch (type.toLowerCase()) {
            case "2", "3", "int", "integer", "long", "bigint" -> "整数";
            case "4", "float", "double", "decimal", "numeric" -> "小数";
            case "1", "date", "datetime", "timestamp", "time", "时间" -> "时间";
            case "5", "bool", "boolean", "布尔值" -> "布尔值";
            case "文本", "整数", "小数" -> type;
            default -> "文本";
        };
    }

    /**
     * 仅建空表（绑定主题库）：不写入行，供保存策略快速登记；真正拉数交给立即同步 / cron。
     */
    public void ensureEmptyTable(String schema, String tableName, Map<String, Object> preview) {
        List<String> columnNames = new ArrayList<>();
        List<String> columnTypes = new ArrayList<>();
        extractColumns(resolveDataBlock(preview), preview, columnNames, columnTypes);
        if (columnNames.isEmpty()) {
            throw new IllegalStateException("绑定失败：预览结果无字段");
        }
        platformHttp.materializeEnsureTable(schema, tableName, toColumnPayload(columnNames, columnTypes));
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
