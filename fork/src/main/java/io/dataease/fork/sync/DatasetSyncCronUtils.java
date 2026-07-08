package io.dataease.fork.sync;

import java.util.Locale;
import org.apache.commons.lang3.StringUtils;
import org.quartz.CronExpression;

public final class DatasetSyncCronUtils {

    public static final String DEFAULT_CRON = "0 0 0 * * ?";

    private DatasetSyncCronUtils() {}

    public static String dailyCron(int hour, int minute, int second) {
        return String.format(Locale.ROOT, "%d %d %d * * ?", second, minute, hour);
    }

    public static String normalizeCron(String cron) {
        String value = StringUtils.defaultIfBlank(cron, DEFAULT_CRON).trim();
        if (!CronExpression.isValidExpression(value)) {
            throw new IllegalArgumentException("无效的 cron 表达式: " + value);
        }
        return value;
    }

    public static int[] parseDailyTime(String cron) {
        String normalized = normalizeCron(cron);
        String[] parts = normalized.split("\\s+");
        if (parts.length < 3) {
            return new int[] {0, 0, 0};
        }
        return new int[] {
            Integer.parseInt(parts[2]),
            Integer.parseInt(parts[1]),
            Integer.parseInt(parts[0])
        };
    }
}
