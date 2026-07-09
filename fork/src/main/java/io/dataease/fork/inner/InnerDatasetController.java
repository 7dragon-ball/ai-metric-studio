package io.dataease.fork.inner;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.dataset.manage.DatasetGroupManage;
import io.dataease.exception.DEException;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("inner/datasets")
public class InnerDatasetController {

    private static final int PREVIEW_MAX_LIMIT = 1_000;
    private static final int EXECUTE_MAX_LIMIT = 1_000;

    private final DatasetGroupManage datasetGroupManage;
    private final DatasetDataManage datasetDataManage;

    public InnerDatasetController(DatasetGroupManage datasetGroupManage, DatasetDataManage datasetDataManage) {
        this.datasetGroupManage = datasetGroupManage;
        this.datasetDataManage = datasetDataManage;
    }

    @PostMapping("/{id}/preview")
    public Map<String, Object> preview(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        int limit = resolveLimit(body, PREVIEW_MAX_LIMIT);
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(id);
        return datasetDataManage.previewDataWithLimit(dataset, 0, limit, false, true);
    }

    @PostMapping("/{id}/execute")
    public Map<String, Object> execute(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        int limit = resolveLimit(body, EXECUTE_MAX_LIMIT);
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(id);
        return datasetDataManage.previewDataWithLimit(dataset, 0, limit, false, true);
    }

    private static int resolveLimit(Map<String, Object> body, int defaultLimit) {
        int limit = defaultLimit;
        if (body != null && body.get("limit") != null) {
            try {
                limit = Integer.parseInt(String.valueOf(body.get("limit")));
            } catch (NumberFormatException ex) {
                DEException.throwException("limit 参数无效");
            }
        }
        if (limit < 1) {
            limit = 1;
        } else if (limit > defaultLimit) {
            limit = defaultLimit;
        }
        return limit;
    }
}
