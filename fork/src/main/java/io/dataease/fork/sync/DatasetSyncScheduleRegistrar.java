package io.dataease.fork.sync;

import io.dataease.job.schedule.ScheduleManager;
import io.dataease.utils.LogUtil;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.quartz.JobDataMap;
import org.quartz.JobKey;
import org.quartz.TriggerKey;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class DatasetSyncScheduleRegistrar implements ApplicationRunner {
    private static final String JOB_GROUP = "METRIC_STUDIO_SYNC";

    private final ScheduleManager scheduleManager;
    private final DatasetSyncRepository syncRepository;

    public DatasetSyncScheduleRegistrar(ScheduleManager scheduleManager, DatasetSyncRepository syncRepository) {
        this.scheduleManager = scheduleManager;
        this.syncRepository = syncRepository;
    }

    @Override
    public void run(ApplicationArguments args) {
        initAll();
    }

    public void initAll() {        List<Map<String, Object>> datasets = syncRepository.listEnabledDatasets();
        LogUtil.info("Metric Studio sync scheduler init, enabled datasets=" + datasets.size());
        for (Map<String, Object> item : datasets) {
            Long datasetId = Long.parseLong(String.valueOf(item.get("id")));
            String cron = String.valueOf(item.getOrDefault("sync_cron", DatasetSyncCronUtils.DEFAULT_CRON));
            register(datasetId, cron);
        }
    }

    public void register(Long datasetId, String cron) {
        String normalizedCron = DatasetSyncCronUtils.normalizeCron(cron);
        JobKey jobKey = jobKey(datasetId);
        TriggerKey triggerKey = triggerKey(datasetId);
        JobDataMap jobDataMap = new JobDataMap();
        jobDataMap.put("datasetId", datasetId);
        scheduleManager.addOrUpdateCronJob(
                jobKey,
                triggerKey,
                MetricStudioSyncJob.class,
                normalizedCron,
                new Date(),
                null,
                jobDataMap);
        LogUtil.info("Metric Studio sync job registered, datasetId=" + datasetId + ", cron=" + normalizedCron);
    }

    public void unregister(Long datasetId) {
        JobKey jobKey = jobKey(datasetId);
        TriggerKey triggerKey = triggerKey(datasetId);
        if (scheduleManager.exist(jobKey)) {
            scheduleManager.removeJob(jobKey, triggerKey);
            LogUtil.info("Metric Studio sync job removed, datasetId=" + datasetId);
        }
    }

    private JobKey jobKey(Long datasetId) {        return new JobKey("ms-sync-" + datasetId, JOB_GROUP);
    }

    private TriggerKey triggerKey(Long datasetId) {
        return new TriggerKey("ms-sync-" + datasetId, JOB_GROUP);
    }
}
