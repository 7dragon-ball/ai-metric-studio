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
        return publishService.publish(id, topicSetId);
    }

    @PostMapping("/{id}/republish")
    public Map<String, Object> republish(@PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body)
            throws Exception {
        Long topicSetId = body == null ? null : toLong(body.get("topicSetId"));
        return publishService.republish(id, topicSetId);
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
        return Long.parseLong(String.valueOf(value));
    }
}
