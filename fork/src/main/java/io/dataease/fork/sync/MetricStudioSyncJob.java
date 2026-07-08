package io.dataease.fork.sync;

import io.dataease.fork.context.DataPermissionContext;
import io.dataease.fork.context.ForkRequestContext;
import io.dataease.utils.CommonBeanFactory;
import io.dataease.utils.LogUtil;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.stereotype.Component;

@Component
@DisallowConcurrentExecution
public class MetricStudioSyncJob implements Job {

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        JobDataMap jobDataMap = context.getJobDetail().getJobDataMap();
        Long datasetId = jobDataMap.getLong("datasetId");
        DatasetSyncService syncService = CommonBeanFactory.getBean(DatasetSyncService.class);
        if (syncService == null) {
            LogUtil.error("MetricStudioSyncJob: DatasetSyncService not found");
            return;
        }
        ForkRequestContext.setTenantId("system");
        DataPermissionContext.disableFilter();
        try {
            syncService.runSync(datasetId, "cron");
        } catch (Exception ex) {
            LogUtil.error("MetricStudioSyncJob failed, datasetId=" + datasetId + ": " + ex.getMessage(), ex);
        } finally {
            DataPermissionContext.clear();
            ForkRequestContext.clear();
        }
    }
}
