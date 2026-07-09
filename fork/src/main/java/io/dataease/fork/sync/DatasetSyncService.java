package io.dataease.fork.sync;



import io.dataease.api.dataset.union.DatasetGroupInfoDTO;

import io.dataease.dataset.manage.DatasetDataManage;

import io.dataease.dataset.manage.DatasetGroupManage;

import io.dataease.exception.DEException;
import io.dataease.fork.config.ForkProperties;

import io.dataease.fork.platform.PlatformTopicSetClient;

import io.dataease.fork.publish.DatasetPublishRepository;

import io.dataease.fork.publish.DuckDbMaterializer;

import java.util.HashMap;

import java.util.List;

import java.util.Map;

import org.apache.commons.lang3.StringUtils;

import org.springframework.stereotype.Service;



@Service

public class DatasetSyncService {



    private final DatasetGroupManage datasetGroupManage;

    private final DatasetDataManage datasetDataManage;

    private final DuckDbMaterializer duckDbMaterializer;

    private final DatasetSyncRepository syncRepository;

    private final DatasetPublishRepository publishRepository;

    private final PlatformTopicSetClient topicSetClient;

    private final DatasetSyncScheduleRegistrar scheduleRegistrar;

    private final ForkProperties forkProperties;



    public DatasetSyncService(

            DatasetGroupManage datasetGroupManage,

            DatasetDataManage datasetDataManage,

            DuckDbMaterializer duckDbMaterializer,

            DatasetSyncRepository syncRepository,

            DatasetPublishRepository publishRepository,

            PlatformTopicSetClient topicSetClient,

            DatasetSyncScheduleRegistrar scheduleRegistrar,

            ForkProperties forkProperties) {

        this.datasetGroupManage = datasetGroupManage;

        this.datasetDataManage = datasetDataManage;

        this.duckDbMaterializer = duckDbMaterializer;

        this.syncRepository = syncRepository;

        this.publishRepository = publishRepository;

        this.topicSetClient = topicSetClient;

        this.scheduleRegistrar = scheduleRegistrar;

        this.forkProperties = forkProperties;

    }



    public Map<String, Object> getSyncConfig(Long datasetId) {

        return syncRepository.getSyncConfig(datasetId);

    }



    public Map<String, Object> saveSyncConfig(Long datasetId, boolean enabled, String cron) {

        String normalizedCron = enabled

                ? DatasetSyncCronUtils.normalizeCron(cron)

                : StringUtils.defaultIfBlank(cron, DatasetSyncCronUtils.DEFAULT_CRON);

        syncRepository.updateSyncConfig(datasetId, enabled, normalizedCron);
        if (enabled) {
            String publishStatus = publishRepository.findPublishMeta(datasetId)
                    .map(meta -> String.valueOf(meta.getOrDefault("publish_status", "")))
                    .orElse("");
            if (!"published".equals(publishStatus)) {
                throw new IllegalStateException("请先发布到主题库后再开启定时同步");
            }
            scheduleRegistrar.register(datasetId, normalizedCron);
        } else {
            scheduleRegistrar.unregister(datasetId);
        }
        return syncRepository.getSyncConfig(datasetId);

    }



    public Map<String, Object> runSync(Long datasetId, String triggerType) throws Exception {
        Map<String, Object> meta = publishRepository.findPublishMeta(datasetId).orElse(null);
        if (meta == null) {
            DEException.throwException("主题库未发布");
            return Map.of();
        }

        if (!publishRepository.tryMarkSyncRunning(datasetId)) {
            DEException.throwException("当前数据集正在进行数据同步，请稍后再试");
            return Map.of();
        }

        try {

            DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(datasetId);

            String schema = String.valueOf(meta.get("duckdb_schema"));

            String tableName = String.valueOf(meta.get("publish_table_name"));

            long rowCount = duckDbMaterializer.materializePaged(

                    schema,

                    tableName,

                    (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),

                    forkProperties.getMaterializePageSize(),

                    forkProperties.getMaterializeMaxRows());



            Long topicSetDsId = meta.get("topic_set_ds_id") == null

                    ? null

                    : Long.parseLong(String.valueOf(meta.get("topic_set_ds_id")));

            topicSetClient.syncDone(topicSetDsId, tableName, rowCount, null);

            publishRepository.markSyncStatus(datasetId, "success");

            syncRepository.insertSyncLog(datasetId, triggerType, "success", rowCount, null);



            Map<String, Object> result = new HashMap<>();

            result.put("datasetId", datasetId);

            result.put("rowCount", rowCount);

            result.put("syncStatus", "success");

            return result;

        } catch (Exception ex) {

            publishRepository.markSyncStatus(datasetId, "failed");

            syncRepository.insertSyncLog(datasetId, triggerType, "failed", null, ex.getMessage());

            Object topicSetDsId = meta.get("topic_set_ds_id");

            if (topicSetDsId != null) {

                topicSetClient.syncDone(

                        Long.parseLong(String.valueOf(topicSetDsId)),

                        String.valueOf(meta.get("publish_table_name")),

                        null,

                        ex.getMessage());

            }

            DEException.throwException("同步失败: " + ex.getMessage());

            return Map.of();

        }

    }



    public List<Map<String, Object>> listLogs(Long datasetId) {

        return syncRepository.listSyncLogs(datasetId, 50);

    }



    public void disableSchedule(Long datasetId) {
        syncRepository.updateSyncConfig(datasetId, false, DatasetSyncCronUtils.DEFAULT_CRON);
        scheduleRegistrar.unregister(datasetId);
    }

    public void refreshScheduleFromConfig(Long datasetId) {
        Map<String, Object> cfg = syncRepository.getSyncConfig(datasetId);
        boolean enabled = cfg.get("sync_enabled") != null
                && (Integer.parseInt(String.valueOf(cfg.get("sync_enabled"))) == 1
                        || Boolean.TRUE.equals(cfg.get("sync_enabled")));
        if (!enabled) {
            scheduleRegistrar.unregister(datasetId);
            return;
        }
        String publishStatus = publishRepository.findPublishMeta(datasetId)
                .map(meta -> String.valueOf(meta.getOrDefault("publish_status", "")))
                .orElse("");
        if (!"published".equals(publishStatus)) {
            return;
        }
        scheduleRegistrar.register(datasetId, String.valueOf(cfg.getOrDefault("sync_cron", DatasetSyncCronUtils.DEFAULT_CRON)));
    }
}

