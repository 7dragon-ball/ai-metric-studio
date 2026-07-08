package io.dataease.fork.publish;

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
                    return Optional.of(Map.of(
                            "id", rs.getLong("id"),
                            "name", rs.getString("name"),
                            "publish_status", rs.getString("publish_status"),
                            "publish_table_name", rs.getString("publish_table_name"),
                            "topic_set_ds_id", rs.getObject("topic_set_ds_id"),
                            "duckdb_schema", rs.getString("duckdb_schema"),
                            "sync_enabled", rs.getObject("sync_enabled"),
                            "sync_cron", rs.getString("sync_cron"),
                            "sync_status", rs.getString("sync_status")));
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
        String status = jdbcTemplate.queryForObject(
                "SELECT sync_status FROM core_dataset_group WHERE id = ?",
                String.class,
                datasetId);
        return "running".equalsIgnoreCase(status);
    }

    public void markSyncStatus(Long datasetId, String status) {
        jdbcTemplate.update(
                "UPDATE core_dataset_group SET sync_status = ?, last_update_time = ? WHERE id = ?",
                status,
                System.currentTimeMillis(),
                datasetId);
    }
}
