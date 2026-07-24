package io.dataease.fork.config;

import io.dataease.utils.LogUtil;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class DuckDbEnvironmentValidator implements ApplicationRunner {

    private final ForkProperties forkProperties;

    public DuckDbEnvironmentValidator(ForkProperties forkProperties) {
        this.forkProperties = forkProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String configuredPath = forkProperties.getDuckdbPath();
        Path path = Path.of(configuredPath).toAbsolutePath().normalize();
        File file = path.toFile();
        File parent = file.getParentFile();
        LogUtil.info("Metric Studio DuckDB path=" + path);

        if (parent != null && !parent.exists()) {
            LogUtil.warn("Metric Studio DuckDB parent directory does not exist, will be created on first write: "
                    + parent.getAbsolutePath());
        } else if (parent != null && !Files.isWritable(parent.toPath())) {
            LogUtil.warn("Metric Studio DuckDB parent directory is not writable: " + parent.getAbsolutePath());
        }

        if (file.exists()) {
            LogUtil.info("Metric Studio DuckDB file exists, size=" + file.length() + " bytes");
        } else {
            LogUtil.info("Metric Studio DuckDB file will be created on first materialize");
        }

        LogUtil.info("Metric Studio materialize limits: pageSize="
                + forkProperties.getMaterializePageSize()
                + ", maxRows="
                + forkProperties.getMaterializeMaxRows()
                + ", insertBatchSize="
                + forkProperties.getMaterializeInsertBatchSize()
                + ". DuckDB writes go via platform Inner API; MS_DUCKDB_PATH is for path rewrite only.");
    }
}
