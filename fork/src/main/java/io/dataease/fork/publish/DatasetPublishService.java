package io.dataease.fork.publish;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.dataset.manage.DatasetGroupManage;
import io.dataease.exception.DEException;
import io.dataease.fork.config.ForkProperties;
import io.dataease.fork.platform.PlatformHttpClient;
import io.dataease.fork.sync.DatasetSyncService;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DatasetPublishService {

    private static final Logger log = LoggerFactory.getLogger(DatasetPublishService.class);
    private static final Pattern SLUG_PATTERN = Pattern.compile("[^a-zA-Z0-9_\\u4e00-\\u9fa5]+");

    private final DatasetGroupManage datasetGroupManage;
    private final DatasetDataManage datasetDataManage;
    private final DuckDbMaterializer duckDbMaterializer;
    private final DatasetPublishRepository publishRepository;
    private final PlatformHttpClient platformHttp;
    private final ForkProperties forkProperties;
    private final DatasetSyncService datasetSyncService;

    public DatasetPublishService(
            DatasetGroupManage datasetGroupManage,
            DatasetDataManage datasetDataManage,
            DuckDbMaterializer duckDbMaterializer,
            DatasetPublishRepository publishRepository,
            PlatformHttpClient platformHttp,
            ForkProperties forkProperties,
            DatasetSyncService datasetSyncService) {
        this.datasetGroupManage = datasetGroupManage;
        this.datasetDataManage = datasetDataManage;
        this.duckDbMaterializer = duckDbMaterializer;
        this.publishRepository = publishRepository;
        this.platformHttp = platformHttp;
        this.forkProperties = forkProperties;
        this.datasetSyncService = datasetSyncService;
    }

    public Map<String, Object> publish(Long datasetId, Long topicSetId) throws Exception {
        guardNotSyncing(datasetId);
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(datasetId);
        if (dataset == null) {
            DEException.throwException("数据集不存在");
        }
        String tableName = buildMetricTableName(dataset.getName(), datasetId);
        Map<String, Object> preview = datasetDataManage.previewDataWithLimit(
                dataset, 0, forkProperties.getMaterializePageSize(), false, true);

        Map<String, Object> registerResult = null;
        Long topicSetDsId = null;
        String schema = "main";
        try {
            registerResult = platformHttp.registerTopicSet(
                    String.valueOf(datasetId),
                    topicSetId,
                    tableName,
                    duckDbMaterializer.toFieldPayload(preview),
                    null,
                    dataset.getName(),
                    dataset.getName());

            Object topicSetDsIdObj = registerResult.get("topic_set_ds_id");
            if (topicSetDsIdObj == null) {
                topicSetDsIdObj = registerResult.get("topicSetDsId");
            }
            topicSetDsId = topicSetDsIdObj == null ? null : Long.parseLong(String.valueOf(topicSetDsIdObj));
            schema = registerResult.get("duckdb_schema") != null
                    ? String.valueOf(registerResult.get("duckdb_schema"))
                    : (topicSetDsId == null ? "main" : "ts_" + topicSetDsId);

            long rowCount = duckDbMaterializer.materializePaged(
                    schema,
                    tableName,
                    (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),
                    forkProperties.getMaterializePageSize(),
                    forkProperties.getMaterializeMaxRows());

            publishRepository.updatePublishMeta(datasetId, "published", tableName, topicSetDsId, schema);
            platformHttp.topicSetSyncDone(topicSetDsId, tableName, rowCount, null);
            datasetSyncService.refreshScheduleFromConfig(datasetId);

            Map<String, Object> result = new HashMap<>();
            result.put("datasetId", datasetId);
            result.put("publishTableName", tableName);
            result.put("topicSetDsId", topicSetDsId);
            result.put("duckdbSchema", schema);
            result.put("rowCount", rowCount);
            result.put("publishStatus", "published");
            return result;
        } catch (Exception ex) {
            rollbackPublish(String.valueOf(datasetId), schema, tableName, topicSetDsId);
            if (ex instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            DEException.throwException("发布失败: " + ex.getMessage());
            return Map.of();
        }
    }

    public Map<String, Object> republish(Long datasetId, Long topicSetId) throws Exception {
        guardNotSyncing(datasetId);
        Map<String, Object> meta = publishRepository.findPublishMeta(datasetId).orElse(Map.of());
        if ("published".equals(String.valueOf(meta.getOrDefault("publish_status", "")))) {
            return rematerializePublished(datasetId, topicSetId, meta);
        }
        return publish(datasetId, topicSetId);
    }

    public Map<String, Object> unpublish(Long datasetId) throws Exception {
        guardNotSyncing(datasetId);
        Map<String, Object> meta = publishRepository.findPublishMeta(datasetId).orElse(Map.of());
        String tableName = String.valueOf(meta.getOrDefault("publish_table_name", ""));
        String schema = String.valueOf(meta.getOrDefault("duckdb_schema", "main"));
        if (StringUtils.isNotBlank(tableName) && !"null".equals(tableName)) {
            duckDbMaterializer.dropTable(schema, tableName);
        }
        platformHttp.unregisterTopicSet(String.valueOf(datasetId));
        datasetSyncService.disableSchedule(datasetId);
        publishRepository.clearPublishMeta(datasetId);
        return Map.of("datasetId", datasetId, "publishStatus", "unpublished");
    }

    public Map<String, Object> getPublishStatus(Long datasetId) {
        return publishRepository.findPublishMeta(datasetId).orElse(Map.of("datasetId", datasetId));
    }

    private Map<String, Object> rematerializePublished(Long datasetId, Long topicSetId, Map<String, Object> meta)
            throws Exception {
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(datasetId);
        if (dataset == null) {
            DEException.throwException("数据集不存在");
        }
        String tableName = String.valueOf(meta.get("publish_table_name"));
        String schema = String.valueOf(meta.getOrDefault("duckdb_schema", "main"));
        Long topicSetDsId = meta.get("topic_set_ds_id") == null
                ? null
                : Long.parseLong(String.valueOf(meta.get("topic_set_ds_id")));

        long rowCount = duckDbMaterializer.materializePaged(
                schema,
                tableName,
                (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),
                forkProperties.getMaterializePageSize(),
                forkProperties.getMaterializeMaxRows());

        if (topicSetId != null) {
            Map<String, Object> preview = datasetDataManage.previewDataWithLimit(
                    dataset, 0, forkProperties.getMaterializePageSize(), false, true);
            Map<String, Object> registerResult = platformHttp.registerTopicSet(
                    String.valueOf(datasetId),
                    topicSetId,
                    tableName,
                    duckDbMaterializer.toFieldPayload(preview),
                    schema,
                    dataset.getName(),
                    dataset.getName());
            Object topicSetDsIdObj = registerResult.get("topic_set_ds_id");
            if (topicSetDsIdObj == null) {
                topicSetDsIdObj = registerResult.get("topicSetDsId");
            }
            if (topicSetDsIdObj != null) {
                topicSetDsId = Long.parseLong(String.valueOf(topicSetDsIdObj));
            }
        }

        publishRepository.updatePublishMeta(datasetId, "published", tableName, topicSetDsId, schema);
        platformHttp.topicSetSyncDone(topicSetDsId, tableName, rowCount, null);
        datasetSyncService.refreshScheduleFromConfig(datasetId);

        Map<String, Object> result = new HashMap<>();
        result.put("datasetId", datasetId);
        result.put("publishTableName", tableName);
        result.put("topicSetDsId", topicSetDsId);
        result.put("duckdbSchema", schema);
        result.put("rowCount", rowCount);
        result.put("publishStatus", "published");
        return result;
    }

    private void rollbackPublish(String datasetId, String schema, String tableName, Long topicSetDsId) {
        try {
            platformHttp.unregisterTopicSet(datasetId);
        } catch (Exception ex) {
            log.warn("rollback unregister failed, datasetId={}: {}", datasetId, ex.getMessage());
        }
        if (StringUtils.isNotBlank(tableName) && !"null".equals(tableName)) {
            try {
                duckDbMaterializer.dropTable(schema, tableName);
            } catch (Exception ex) {
                log.warn("rollback drop table failed, table={}: {}", tableName, ex.getMessage());
            }
        }
        if (topicSetDsId != null) {
            try {
                platformHttp.topicSetSyncDone(topicSetDsId, tableName, null, "publish failed");
            } catch (Exception ex) {
                log.warn("rollback syncDone failed, topicSetDsId={}: {}", topicSetDsId, ex.getMessage());
            }
        }
    }

    private void guardNotSyncing(Long datasetId) {
        if (publishRepository.isSyncRunning(datasetId)) {
            DEException.throwException("当前数据集正在进行数据同步，无法编辑或发布");
        }
    }

    private String buildMetricTableName(String datasetName, Long datasetId) {
        String slug = SLUG_PATTERN.matcher(StringUtils.defaultString(datasetName)).replaceAll("_");
        slug = StringUtils.strip(slug, "_");
        if (StringUtils.isBlank(slug)) {
            slug = "dataset";
        }
        if (!slug.startsWith("metric_")) {
            slug = "metric_" + slug;
        }
        return (slug + "_" + datasetId).toLowerCase();
    }
}
