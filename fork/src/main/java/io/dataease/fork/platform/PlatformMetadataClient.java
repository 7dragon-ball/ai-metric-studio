package io.dataease.fork.platform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

@Component
public class PlatformMetadataClient {

    private final PlatformHttpClient httpClient;

    public PlatformMetadataClient(PlatformHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public List<Map<String, Object>> listTables(Long datasourceId, String tableName) {
        Map<String, String> query = new HashMap<>();
        if (StringUtils.isNotBlank(tableName)) {
            query.put("tableName", tableName);
        }
        return httpClient.getList("/inner/db_config/" + datasourceId + "/ds/tables", query);
    }

    public List<Map<String, Object>> listColumns(Long datasourceId, String tableName) {
        Map<String, String> query = new HashMap<>();
        query.put("tableName", tableName);
        return httpClient.getList("/inner/db_config/" + datasourceId + "/ds/columns", query);
    }
}
