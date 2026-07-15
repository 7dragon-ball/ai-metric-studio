package io.dataease.fork.sync;

import com.fasterxml.jackson.core.type.TypeReference;
import io.dataease.utils.JsonUtil;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DatasetSyncRepository {

    private final JdbcTemplate jdbcTemplate;

    public DatasetSyncRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> getSyncConfig(Long datasetId) {
        return jdbcTemplate.queryForMap(
                """
                SELECT id, sync_enabled, sync_cron, sync_status, publish_table_name,
                       topic_set_ds_id, duckdb_schema, publish_status,
                       sync_mode, sync_upsert_keys, sync_force_replace
                FROM core_dataset_group WHERE id = ?
                """,
                datasetId);
    }

    public void updateSyncConfig(
            Long datasetId,
            boolean enabled,
            String cron,
            String syncMode,
            String syncUpsertKeysJson,
            boolean forceReplace) {
        jdbcTemplate.update(
                """
                UPDATE core_dataset_group
                SET sync_enabled = ?, sync_cron = ?, sync_mode = ?,
                    sync_upsert_keys = ?, sync_force_replace = ?
                WHERE id = ?
                """,
                enabled ? 1 : 0,
                cron,
                StringUtils.defaultIfBlank(syncMode, "FULL_REPLACE"),
                syncUpsertKeysJson,
                forceReplace ? 1 : 0,
                datasetId);
    }

    /** Backward-compatible overload used by disable/refresh paths. */
    public void updateSyncConfig(Long datasetId, boolean enabled, String cron) {
        Map<String, Object> current = getSyncConfig(datasetId);
        updateSyncConfig(
                datasetId,
                enabled,
                cron,
                String.valueOf(current.getOrDefault("sync_mode", "FULL_REPLACE")),
                current.get("sync_upsert_keys") == null ? null : String.valueOf(current.get("sync_upsert_keys")),
                isForceReplace(current));
    }

    public void clearForceReplace(Long datasetId) {
        jdbcTemplate.update(
                "UPDATE core_dataset_group SET sync_force_replace = 0 WHERE id = ?",
                datasetId);
    }

    public void insertSyncLog(Long datasetId, String triggerType, String status, Long rowCount, String error) {
        long now = System.currentTimeMillis();
        jdbcTemplate.update(
                """
                INSERT INTO core_dataset_sync_log
                (dataset_id, trigger_type, task_status, row_count, error_msg, start_time, end_time)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                datasetId,
                triggerType,
                status,
                rowCount,
                error,
                now,
                now);
    }

    public List<Map<String, Object>> listSyncLogs(Long datasetId, int limit) {
        return jdbcTemplate.queryForList(
                """
                SELECT id, dataset_id, trigger_type, task_status, row_count, error_msg, start_time, end_time
                FROM core_dataset_sync_log
                WHERE dataset_id = ?
                ORDER BY start_time DESC
                LIMIT ?
                """,
                datasetId,
                limit);
    }

    public List<Map<String, Object>> listEnabledDatasets() {
        return jdbcTemplate.queryForList(
                """
                SELECT id, sync_cron, publish_table_name, topic_set_ds_id, duckdb_schema
                FROM core_dataset_group
                WHERE sync_enabled = 1 AND publish_status = 'published'
                """);
    }

    public static boolean isForceReplace(Map<String, Object> cfg) {
        Object v = cfg.get("sync_force_replace");
        if (v == null) {
            return false;
        }
        if (v instanceof Number n) {
            return n.intValue() == 1;
        }
        return "1".equals(String.valueOf(v)) || Boolean.TRUE.equals(v);
    }

    public static List<String> parseUpsertKeys(Object raw) {
        if (raw == null) {
            return Collections.emptyList();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return Collections.emptyList();
        }
        List<String> keys = JsonUtil.parseList(text, new TypeReference<>() {});
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        return keys.stream().filter(StringUtils::isNotBlank).toList();
    }
}
