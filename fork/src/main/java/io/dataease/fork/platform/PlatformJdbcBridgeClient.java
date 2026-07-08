package io.dataease.fork.platform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class PlatformJdbcBridgeClient {

    private final PlatformHttpClient httpClient;

    public PlatformJdbcBridgeClient(PlatformHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public Map<String, Object> getExecBridge(Long datasourceId, String tenantId) {
        Map<String, String> query = new HashMap<>();
        if (tenantId != null) {
            query.put("tenant_id", tenantId);
        }
        return httpClient.getMap("/inner/db_config/" + datasourceId + "/exec-bridge", query);
    }
}
