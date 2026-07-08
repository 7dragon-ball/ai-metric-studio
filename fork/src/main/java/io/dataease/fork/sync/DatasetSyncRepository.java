package io.dataease.fork.sync;

import java.util.List;
import java.util.Map;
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
                       topic_set_ds_id, duckdb_schema
                FROM core_dataset_group WHERE id = ?
                """,
                datasetId);
    }

    public void updateSyncConfig(Long datasetId, boolean enabled, String cron) {
        jdbcTemplate.update(
                "UPDATE core_dataset_group SET sync_enabled = ?, sync_cron = ? WHERE id = ?",
                enabled ? 1 : 0,
                cron,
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
}
