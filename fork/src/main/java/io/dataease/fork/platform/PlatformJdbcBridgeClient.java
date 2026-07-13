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

    /**
     * 获取 Calcite 执行用 JDBC 参数。
     * {@code tenantId} 为 null 时不按平台租户过滤（Metric 侧 bind 只存 platformDsId）。
     */
    public Map<String, Object> getExecBridge(Long datasourceId, String tenantId) {
        Map<String, String> query = new HashMap<>();
        if (tenantId != null) {
            query.put("tenant_id", tenantId);
        }
        return httpClient.getMap("/inner/db_config/" + datasourceId + "/exec-bridge", query);
    }
}
