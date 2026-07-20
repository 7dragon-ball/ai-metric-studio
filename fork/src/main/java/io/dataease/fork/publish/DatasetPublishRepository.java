package io.dataease.fork.publish;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DatasetPublishRepository {

    private final JdbcTemplate jdbcTemplate;

    public DatasetPublishRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Map<String, Object>> findPublishMeta(Long datasetId) {
        return jdbcTemplate.query(
                """
                SELECT id, name, publish_status, publish_table_name, topic_set_ds_id,
                       duckdb_schema, sync_enabled, sync_cron, sync_status
                FROM core_dataset_group WHERE id = ?
                """,
                rs -> {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    // 未发布时 publish_* 多为 null；Map.of 不允许 null，须用可变 Map
                    Map<String, Object> meta = new HashMap<>();
                    meta.put("id", rs.getLong("id"));
                    meta.put("name", rs.getString("name"));
                    meta.put("publish_status", rs.getString("publish_status"));
                    meta.put("publish_table_name", rs.getString("publish_table_name"));
                    meta.put("topic_set_ds_id", rs.getObject("topic_set_ds_id"));
                    meta.put("duckdb_schema", rs.getString("duckdb_schema"));
                    meta.put("sync_enabled", rs.getObject("sync_enabled"));
                    meta.put("sync_cron", rs.getString("sync_cron"));
                    meta.put("sync_status", rs.getString("sync_status"));
                    return Optional.of(meta);
                },
                datasetId);
    }

    public void updatePublishMeta(
            Long datasetId,
            String publishStatus,
            String tableName,
            Long topicSetDsId,
            String duckdbSchema) {
        jdbcTemplate.update(
                """
                UPDATE core_dataset_group
                SET publish_status = ?, publish_table_name = ?, topic_set_ds_id = ?,
                    duckdb_schema = ?, sync_status = 'success', last_update_time = ?
                WHERE id = ?
                """,
                publishStatus,
                tableName,
                topicSetDsId,
                duckdbSchema,
                System.currentTimeMillis(),
                datasetId);
    }

    public void clearPublishMeta(Long datasetId) {
        jdbcTemplate.update(
                """
                UPDATE core_dataset_group
                SET publish_status = NULL, publish_table_name = NULL, topic_set_ds_id = NULL,
                    duckdb_schema = NULL, sync_status = NULL
                WHERE id = ?
                """,
                datasetId);
    }

    public boolean isSyncRunning(Long datasetId) {
        List<String> statuses = jdbcTemplate.query(
                "SELECT sync_status FROM core_dataset_group WHERE id = ?",
                (rs, rowNum) -> rs.getString(1),
                datasetId);
        if (statuses.isEmpty()) {
            return false;
        }
        return "running".equalsIgnoreCase(statuses.get(0));
    }

    /** 原子抢占同步锁；返回 false 表示已有同步在进行。 */
    public boolean tryMarkSyncRunning(Long datasetId) {
        int updated = jdbcTemplate.update(
                """
                UPDATE core_dataset_group
                SET sync_status = 'running', last_update_time = ?
                WHERE id = ?
                  AND (sync_status IS NULL OR lower(sync_status) <> 'running')
                """,
                System.currentTimeMillis(),
                datasetId);
        return updated > 0;
    }

    public void markSyncStatus(Long datasetId, String status) {
        jdbcTemplate.update(
                "UPDATE core_dataset_group SET sync_status = ?, last_update_time = ? WHERE id = ?",
                status,
                System.currentTimeMillis(),
                datasetId);
    }
}
