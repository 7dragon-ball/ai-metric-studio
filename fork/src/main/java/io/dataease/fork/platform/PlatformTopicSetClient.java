package io.dataease.fork.platform;

import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.context.ForkRequestContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class PlatformTopicSetClient {

    private final PlatformHttpClient httpClient;

    public PlatformTopicSetClient(PlatformHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public Map<String, Object> register(
            String datasetId,
            Long topicSetId,
            String tableName,
            List<Map<String, Object>> fields,
            String duckdbSchema,
            String displayName,
            String description) {
        Map<String, Object> body = new HashMap<>();
        body.put("dataset_id", datasetId);
        body.put("topic_set_id", topicSetId);
        body.put("table_name", tableName);
        body.put("fields", fields);
        body.put("duckdb_schema", duckdbSchema);
        body.put("display_name", displayName);
        body.put("description", description);
        body.put("tenant_id", ForkRequestContext.getTenantId());
        body.put("creator", ForkRequestContext.getUsername() != null ? ForkRequestContext.getUsername() : "system");
        return httpClient.postMap("/inner/metric-studio/topic-set/register", body);
    }

    public Map<String, Object> unregister(String datasetId) {
        Map<String, Object> body = new HashMap<>();
        body.put("dataset_id", datasetId);
        body.put("tenant_id", ForkRequestContext.getTenantId());
        return httpClient.postMap("/inner/metric-studio/topic-set/unregister", body);
    }

    public Map<String, Object> syncDone(Long topicSetDsId, String tableName, Long rowCount, String error) {
        Map<String, Object> body = new HashMap<>();
        body.put("topic_set_ds_id", topicSetDsId);
        body.put("table_name", tableName);
        body.put("tenant_id", ForkRequestContext.getTenantId());
        body.put("row_count", rowCount);
        body.put("error", error);
        return httpClient.postMap("/inner/metric-studio/topic-set/sync-done", body);
    }

    public List<Map<String, Object>> listTopicSets() {
        Map<String, String> query = new HashMap<>();
        query.put("tenant_id", ForkRequestContext.getTenantId());
        return httpClient.getList("/inner/metric-studio/topic-set/list", query);
    }
}
