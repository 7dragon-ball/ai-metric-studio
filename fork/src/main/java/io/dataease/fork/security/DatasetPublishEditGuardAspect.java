package io.dataease.fork.security;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.exception.DEException;
import io.dataease.fork.publish.DatasetPublishRepository;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.stereotype.Component;

/**
 * 已发布数据集禁止改表结构（save 非 rename）；须先撤回发布再编辑，保证元数据与物化数据一致。
 */
@Aspect
@Component
public class DatasetPublishEditGuardAspect {

    public static final String EDIT_LOCKED_MESSAGE = "当前数据集已发生数据同步，不可编辑";

    private final DatasetPublishRepository publishRepository;

    public DatasetPublishEditGuardAspect(DatasetPublishRepository publishRepository) {
        this.publishRepository = publishRepository;
    }

    @Before(
            "execution(* io.dataease.dataset.manage.DatasetGroupManage.save(..))"
                    + " && args(dto, rename, encode)")
    public void rejectStructureEditWhenPublished(
            DatasetGroupInfoDTO dto, boolean rename, boolean encode) {
        if (rename || dto == null || dto.getId() == null) {
            return;
        }
        if (!StringUtils.equalsIgnoreCase(dto.getNodeType(), "dataset")) {
            return;
        }
        Map<String, Object> meta = publishRepository.findPublishMeta(dto.getId()).orElse(null);
        if (meta == null) {
            return;
        }
        String status = String.valueOf(meta.getOrDefault("publish_status", "")).trim();
        if ("published".equalsIgnoreCase(status)) {
            DEException.throwException(EDIT_LOCKED_MESSAGE);
        }
        Object topicSetDsId = meta.get("topic_set_ds_id");
        if (topicSetDsId != null && StringUtils.isNotBlank(String.valueOf(topicSetDsId))
                && !"null".equalsIgnoreCase(String.valueOf(topicSetDsId))) {
            DEException.throwException(EDIT_LOCKED_MESSAGE);
        }
    }
}
