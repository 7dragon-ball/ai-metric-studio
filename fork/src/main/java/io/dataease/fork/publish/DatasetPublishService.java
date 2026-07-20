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
        return publish(datasetId, topicSetId, true);
    }

    /**
     * @param materialize true=登记后全量物化；false=只绑主题库+建空表，数据由立即同步/cron 拉
     */
    public Map<String, Object> publish(Long datasetId, Long topicSetId, boolean materialize) throws Exception {
        guardNotSyncing(datasetId);
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(datasetId);
        if (dataset == null) {
            DEException.throwException("数据集不存在");
        }
        if (topicSetId == null) {
            DEException.throwException("请选择主题库");
        }
        String tableName = buildMetricTableName(dataset.getName(), datasetId);
        Map<String, Object> registerResult = null;
        Long topicSetDsId = null;
        String schema = "main";
        try {
            // 绑定只需字段结构：小页预览即可；全量物化另走 materialize / runSync
            int previewRows = materialize ? forkProperties.getMaterializePageSize() : 1;
            Map<String, Object> preview = datasetDataManage.previewDataWithLimit(
                    dataset, 0, Math.max(1, previewRows), false, true);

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
            topicSetDsId = toLongId(topicSetDsIdObj);
            if (topicSetDsId == null) {
                DEException.throwException("平台未返回主题库数据源 ID");
            }
            schema = registerResult.get("duckdb_schema") != null
                    ? String.valueOf(registerResult.get("duckdb_schema"))
                    : "ts_" + topicSetDsId;

            long rowCount;
            if (materialize) {
                rowCount = duckDbMaterializer.materializePaged(
                        schema,
                        tableName,
                        (start, count) -> datasetDataManage.previewDataWithLimit(dataset, start, count, false, true),
                        forkProperties.getMaterializePageSize(),
                        forkProperties.getMaterializeMaxRows());
            } else {
                duckDbMaterializer.ensureEmptyTable(schema, tableName, preview);
                rowCount = 0L;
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
            result.put("materialized", materialize);
            return result;
        } catch (DEException ex) {
            // 仅在已登记/物化后回滚，预览阶段失败不要 drop
            if (topicSetDsId != null || registerResult != null) {
                rollbackPublish(String.valueOf(datasetId), schema, tableName, topicSetDsId);
            }
            throw ex;
        } catch (Exception ex) {
            if (topicSetDsId != null || registerResult != null) {
                rollbackPublish(String.valueOf(datasetId), schema, tableName, topicSetDsId);
            }
            log.error("publish failed, datasetId={}, topicSetId={}: {}", datasetId, topicSetId, ex.getMessage(), ex);
            // 必须走 DEException：未处理 RuntimeException 会被 HtmlResourceFilter 收成 HTTP 400 且难排查
            DEException.throwException("发布失败: " + rootMessage(ex));
            return Map.of();
        }
    }

    private static Long toLongId(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        int dot = text.indexOf('.');
        if (dot > 0) {
            text = text.substring(0, dot);
        }
        return Long.parseLong(text);
    }

    private static String rootMessage(Throwable ex) {
        Throwable cur = ex;
        String last = ex.getMessage();
        while (cur != null) {
            if (StringUtils.isNotBlank(cur.getMessage())) {
                last = cur.getMessage();
            }
            cur = cur.getCause();
        }
        return StringUtils.defaultIfBlank(last, ex.getClass().getSimpleName());
    }

    public Map<String, Object> unpublish(Long datasetId) throws Exception {
        guardNotSyncing(datasetId);
        Map<String, Object> meta = publishRepository.findPublishMeta(datasetId).orElse(null);
        if (meta == null) {
            DEException.throwException("数据集不存在");
        }
        String publishStatus = String.valueOf(meta.getOrDefault("publish_status", ""));
        String tableName = String.valueOf(meta.getOrDefault("publish_table_name", ""));
        // 未发布：幂等返回，避免对空元数据做 unregister/drop
        if (StringUtils.isBlank(publishStatus)
                || "null".equalsIgnoreCase(publishStatus)
                || "unpublished".equalsIgnoreCase(publishStatus)) {
            return Map.of(
                    "datasetId", datasetId,
                    "publishStatus", "unpublished",
                    "message", "数据集未发布，无需撤回");
        }
        String schema = String.valueOf(meta.getOrDefault("duckdb_schema", "main"));
        if (StringUtils.isBlank(schema) || "null".equalsIgnoreCase(schema)) {
            schema = "main";
        }
        if (StringUtils.isNotBlank(tableName) && !"null".equalsIgnoreCase(tableName)) {
            duckDbMaterializer.dropTable(schema, tableName);
        }
        platformHttp.unregisterTopicSet(String.valueOf(datasetId));
        datasetSyncService.disableSchedule(datasetId);
        publishRepository.clearPublishMeta(datasetId);
        return Map.of("datasetId", datasetId, "publishStatus", "unpublished");
    }

    public Map<String, Object> getPublishStatus(Long datasetId) {
        Map<String, Object> meta = publishRepository.findPublishMeta(datasetId).orElse(null);
        if (meta == null) {
            Map<String, Object> empty = new HashMap<>();
            empty.put("datasetId", datasetId);
            return empty;
        }
        return meta;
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
