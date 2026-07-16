package io.dataease.fork.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ms")
public class ForkProperties {

    private Platform platform = new Platform();
    private String duckdbPath = "/app/data/storage.duckdb";
    private int materializePageSize = 10_000;
    private int materializeMaxRows = 1_000_000;
    private int materializeInsertBatchSize = 2_000;
    private String defaultTenantId = "1";
    private long defaultOid = 1L;
    /** exec-bridge JDBC 参数短缓存（秒），0 表示禁用 */
    private long execBridgeCacheTtlSeconds = 60;
    /** 平台 token validate 短缓存（秒），0 表示禁用；减轻首屏多接口重复鉴权 */
    private long tokenValidateCacheTtlSeconds = 30;
    private Swagger swagger = new Swagger();

    public Swagger getSwagger() {
        return swagger;
    }

    public void setSwagger(Swagger swagger) {
        this.swagger = swagger;
    }

    public boolean isSwaggerEnabled() {
        return swagger != null && swagger.isEnabled();
    }

    /** 兼容环境变量 MS_SWAGGER_ENABLED → ms.swagger-enabled（Spring 扁平绑定） */
    public void setSwaggerEnabled(boolean enabled) {
        if (this.swagger == null) {
            this.swagger = new Swagger();
        }
        this.swagger.setEnabled(enabled);
    }

    public Platform getPlatform() {
        return platform;
    }

    public void setPlatform(Platform platform) {
        this.platform = platform;
    }

    public String getDuckdbPath() {
        return duckdbPath;
    }

    public void setDuckdbPath(String duckdbPath) {
        this.duckdbPath = duckdbPath;
    }

    public int getMaterializePageSize() {
        return materializePageSize;
    }

    public void setMaterializePageSize(int materializePageSize) {
        this.materializePageSize = materializePageSize;
    }

    public int getMaterializeMaxRows() {
        return materializeMaxRows;
    }

    public void setMaterializeMaxRows(int materializeMaxRows) {
        this.materializeMaxRows = materializeMaxRows;
    }

    public int getMaterializeInsertBatchSize() {
        return materializeInsertBatchSize;
    }

    public void setMaterializeInsertBatchSize(int materializeInsertBatchSize) {
        this.materializeInsertBatchSize = materializeInsertBatchSize;
    }

    public String getDefaultTenantId() {
        return defaultTenantId;
    }

    public void setDefaultTenantId(String defaultTenantId) {
        this.defaultTenantId = defaultTenantId;
    }

    public long getDefaultOid() {
        return defaultOid;
    }

    public void setDefaultOid(long defaultOid) {
        this.defaultOid = defaultOid;
    }

    public long getExecBridgeCacheTtlSeconds() {
        return execBridgeCacheTtlSeconds;
    }

    public void setExecBridgeCacheTtlSeconds(long execBridgeCacheTtlSeconds) {
        this.execBridgeCacheTtlSeconds = execBridgeCacheTtlSeconds;
    }

    public long getTokenValidateCacheTtlSeconds() {
        return tokenValidateCacheTtlSeconds;
    }

    public void setTokenValidateCacheTtlSeconds(long tokenValidateCacheTtlSeconds) {
        this.tokenValidateCacheTtlSeconds = tokenValidateCacheTtlSeconds;
    }

    public static class Platform {
        private String url = "http://ai-platform:8080";

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }
    }

    public static class Swagger {
        /** 默认关闭；内网调试时设 MS_SWAGGER_ENABLED=true */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
