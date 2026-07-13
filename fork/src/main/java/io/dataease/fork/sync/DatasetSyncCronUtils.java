package io.dataease.fork.sync;

import org.apache.commons.lang3.StringUtils;
import org.quartz.CronExpression;

public final class DatasetSyncCronUtils {

    public static final String DEFAULT_CRON = "0 0 0 * * ?";

    private DatasetSyncCronUtils() {}

    public static String normalizeCron(String cron) {
        String value = StringUtils.defaultIfBlank(cron, DEFAULT_CRON).trim();
        if (!CronExpression.isValidExpression(value)) {
            throw new IllegalArgumentException("无效的 cron 表达式: " + value);
        }
        return value;
    }
}
