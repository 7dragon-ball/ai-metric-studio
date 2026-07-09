package io.dataease.fork.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "ms")
public class ForkProperties {

    private Platform platform = new Platform();
    private String duckdbPath = "/app/data/storage.duckdb";
    private String innerSecret = "";
    private int materializePageSize = 10_000;
    private int materializeMaxRows = 1_000_000;
    private int materializeInsertBatchSize = 2_000;
    private String defaultTenantId = "1";
    private long defaultOid = 1L;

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

    public String getInnerSecret() {
        return innerSecret;
    }

    public void setInnerSecret(String innerSecret) {
        this.innerSecret = innerSecret;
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

    public static class Platform {
        private String url = "http://ai-platform:8080";

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }
    }
}
