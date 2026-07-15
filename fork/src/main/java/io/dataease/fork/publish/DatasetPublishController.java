package io.dataease.fork.publish;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("datasets")
public class DatasetPublishController {

    private final DatasetPublishService publishService;

    public DatasetPublishController(DatasetPublishService publishService) {
        this.publishService = publishService;
    }

    @PostMapping("/{id}/publish")
    public Map<String, Object> publish(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        Long topicSetId = body == null ? null : toLong(body.get("topicSetId"));
        // 默认全量物化；同步策略保存传 materialize=false 只绑定
        boolean materialize = body == null || body.get("materialize") == null || toBoolean(body.get("materialize"), true);
        return publishService.publish(id, topicSetId, materialize);
    }

    @PostMapping("/{id}/unpublish")
    public Map<String, Object> unpublish(@PathVariable("id") Long id) throws Exception {
        return publishService.unpublish(id);
    }

    @GetMapping("/{id}/publish")
    public Map<String, Object> publishStatus(@PathVariable("id") Long id) {
        return publishService.getPublishStatus(id);
    }

    private Long toLong(Object value) {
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
        // Jackson Map 偶发 Double（如 12.0），不能直接 parseLong
        int dot = text.indexOf('.');
        if (dot > 0) {
            text = text.substring(0, dot);
        }
        return Long.parseLong(text);
    }

    private boolean toBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(text) || "1".equals(text);
    }
}
