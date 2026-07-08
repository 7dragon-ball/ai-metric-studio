package io.dataease.fork.inner;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.dataset.manage.DatasetGroupManage;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("inner/datasets")
public class InnerDatasetController {

    private final DatasetGroupManage datasetGroupManage;
    private final DatasetDataManage datasetDataManage;

    public InnerDatasetController(DatasetGroupManage datasetGroupManage, DatasetDataManage datasetDataManage) {
        this.datasetGroupManage = datasetGroupManage;
        this.datasetDataManage = datasetDataManage;
    }

    @PostMapping("/{id}/preview")
    public Map<String, Object> preview(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        int limit = body != null && body.get("limit") != null ? Integer.parseInt(String.valueOf(body.get("limit"))) : 100;
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(id);
        return datasetDataManage.previewDataWithLimit(dataset, 0, limit, false, true);
    }

    @PostMapping("/{id}/execute")
    public Map<String, Object> execute(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        int limit = body != null && body.get("limit") != null ? Integer.parseInt(String.valueOf(body.get("limit"))) : 1_000_000;
        DatasetGroupInfoDTO dataset = datasetGroupManage.getDetail(id);
        return datasetDataManage.previewDataWithLimit(dataset, 0, limit, false, true);
    }
}
