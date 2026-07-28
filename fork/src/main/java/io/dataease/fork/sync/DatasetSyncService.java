package io.dataease.fork.sync;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.dataset.manage.DatasetGroupManage;
import io.dataease.exception.DEException;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.platform.PlatformHttpClient;
import io.dataease.fork.publish.DatasetPublishRepository;
import io.dataease.fork.publish.DuckDbMaterializer;
import io.dataease.utils.JsonUtil;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

@Service
public class DatasetSyncService {

    public static final String MODE_FULL_REPLACE = "FULL_REPLACE";
    public static final String MODE_UPSERT = "UPSERT";

    private final DatasetGroupManage datasetGroupManage;
    private final DatasetDataManage datasetDataManage;
    private final DuckDbMaterializer duckDbMaterializer;
    private final DatasetSyncRepository syncRepository;
    private final DatasetPublishRepository publishRepository;
    private final PlatformHttpClient platformHttp;
    private final DatasetSyncScheduleRegistrar scheduleRegistrar;
    private final ForkProperties forkProperties;

    public DatasetSyncService(
            DatasetGroupManage datasetGroupManage,
            DatasetDataManage datasetDataManage,
            DuckDbMaterializer duckDbMaterializer,
            DatasetSyncRepository syncRepository,
            DatasetPublishRepository publishRepository,
            PlatformHttpClient platformHttp,
            DatasetSyncScheduleRegistrar scheduleRegistrar,
            ForkProperties forkProperties) {
        this.datasetGroupManage = datasetGroupManage;
        this.datasetDataManage = datasetDataManage;
        this.duckDbMaterializer = duckDbMaterializer;
        this.syncRepository = syncRepository;
        this.publishRepository = publishRepository;
        this.platformHttp = platformHttp;
        this.scheduleRegistrar = scheduleRegistrar;
        this.forkProperties = forkProperties;
    }

    public Map<String, Object> getSyncConfig(Long datasetId) {
        Map<String, Object> cfg = syncRepository.getSyncConfig(datasetId);
        cfg.put("sync_upsert_keys", DatasetSyncRepository.parseUpsertKeys(cfg.get("sync_upsert_keys")));
        return cfg;
    }

    public Map<String, Object> saveSyncConfig(Long datasetId, Map<String, Object> body) {
        boolean enabled =
                Boolean.TRUE.equals(body.get("enabled")) || "1".equals(String.valueOf(body.get("enabled")));
        String cron = body.get("cron") == null ? null : String.valueOf(body.get("cron"));
        String syncMode = normalizeMode(body.get("sync_mode"));
        List<String> upsertKeys = normalizeKeys(body.get("sync_upsert_keys"));

        if (MODE_UPSERT.equals(syncMode) && upsertKeys.isEmpty()) {
            DEException.throwException("UPSERT 模式请至少选择一个主键字段");
        }

        Map<String, Object> previous = syncRepository.getSyncConfig(datasetId);
        if (previous.get("id") == null) {
            DEException.throwException("数据集不存在");
        }
        List<String> previousKeys = DatasetSyncRepository.parseUpsertKeys(previous.get("sync_upsert_keys"));
        boolean keysChanged = MODE_UPSERT.equals(syncMode) && !Objects.equals(previousKeys, upsertKeys);
        boolean forceReplace = keysChanged || DatasetSyncRepository.isForceReplace(previous);

        String normalizedCron =
                enabled ? DatasetSyncCronUtils.normalizeCron(cron) : StringUtils.defaultIfBlank(cron, DatasetSyncCronUtils.DEFAULT_CRON);
        String keysJson = upsertKeys.isEmpty() ? null : String.valueOf(JsonUtil.toJSONString(upsertKeys));

        syncRepository.updateSyncConfig(datasetId, enabled, normalizedCron, syncMode, keysJson, forceReplace);
        if (enabled) {
            String publishStatus = publishRepository
                    .findPublishMeta(datasetId)
                    .map(meta -> String.valueOf(meta.getOrDefault("publish_status", "")))
                    .orElse("");
            if (!"published".equals(publishStatus)) {
                DEException.throwException("请先发布到主题库后再开启定时同步");
            }
            scheduleRegistrar.register(datasetId, normalizedCron);
        } else {
            scheduleRegistrar.unregister(datasetId);
        }
        return getSyncConfig(datasetId);
    }

    /** @deprecated use {@link #saveSyncConfig(Long, Map)} */
    public Map<String, Object> saveSyncConfig(Long datasetId, boolean enabled, String cron) {
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", enabled);
        body.put("cron", cron);
        return saveSyncConfig(datasetId, body);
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

        Map<String, Object> syncCfg = syncRepository.getSyncConfig(datasetId);
        try {
            DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(datasetId);
            String schema = String.valueOf(meta.get("duckdb_schema"));
            String tableName = String.valueOf(meta.get("publish_table_name"));
            String mode = normalizeMode(syncCfg.get("sync_mode"));
            List<String> upsertKeys = DatasetSyncRepository.parseUpsertKeys(syncCfg.get("sync_upsert_keys"));
            boolean forceReplace = DatasetSyncRepository.isForceReplace(syncCfg);

            long rowCount;
            if (MODE_UPSERT.equals(mode) && !forceReplace) {
                if (upsertKeys.isEmpty()) {
                    throw new IllegalStateException("UPSERT 模式缺少主键配置");
                }
                rowCount = duckDbMaterializer.materializeUpsertPaged(
                        schema,
                        tableName,
                        upsertKeys,
                        (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),
                        forkProperties.getMaterializePageSize(),
                        forkProperties.getMaterializeMaxRows());
            } else {
                rowCount = duckDbMaterializer.materializePaged(
                        schema,
                        tableName,
                        (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),
                        forkProperties.getMaterializePageSize(),
                        forkProperties.getMaterializeMaxRows());
                if (forceReplace) {
                    syncRepository.clearForceReplace(datasetId);
                }
            }

            Long topicSetDsId =
                    meta.get("topic_set_ds_id") == null ? null : Long.parseLong(String.valueOf(meta.get("topic_set_ds_id")));
            platformHttp.topicSetSyncDone(topicSetDsId, tableName, rowCount, null);
            publishRepository.markSyncStatus(datasetId, "success");
            syncRepository.insertSyncLog(datasetId, triggerType, "success", rowCount, null);

            Map<String, Object> result = new HashMap<>();
            result.put("datasetId", datasetId);
            result.put("rowCount", rowCount);
            result.put("syncStatus", "success");
            result.put("syncMode", forceReplace ? MODE_FULL_REPLACE : mode);
            return result;
        } catch (Exception ex) {
            publishRepository.markSyncStatus(datasetId, "failed");
            syncRepository.insertSyncLog(datasetId, triggerType, "failed", null, ex.getMessage());
            Object topicSetDsId = meta.get("topic_set_ds_id");
            if (topicSetDsId != null) {
                platformHttp.topicSetSyncDone(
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
        String publishStatus = publishRepository
                .findPublishMeta(datasetId)
                .map(meta -> String.valueOf(meta.getOrDefault("publish_status", "")))
                .orElse("");
        if (!"published".equals(publishStatus)) {
            return;
        }
        scheduleRegistrar.register(
                datasetId, String.valueOf(cfg.getOrDefault("sync_cron", DatasetSyncCronUtils.DEFAULT_CRON)));
    }

    private static String normalizeMode(Object raw) {
        String mode = raw == null ? MODE_FULL_REPLACE : String.valueOf(raw).trim().toUpperCase();
        if (MODE_UPSERT.equals(mode)) {
            return MODE_UPSERT;
        }
        return MODE_FULL_REPLACE;
    }

    @SuppressWarnings("unchecked")
    private static List<String> normalizeKeys(Object raw) {
        if (raw instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf).filter(StringUtils::isNotBlank).toList();
        }
        return DatasetSyncRepository.parseUpsertKeys(raw);
    }
}
