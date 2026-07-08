package io.dataease.fork.inner;

import io.dataease.fork.permission.PermissionDatasetService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("inner/dataset")
public class InnerDatasetPermissionController {

    private final PermissionDatasetService permissionDatasetService;

    public InnerDatasetPermissionController(PermissionDatasetService permissionDatasetService) {
        this.permissionDatasetService = permissionDatasetService;
    }

    @PostMapping("/batch-exist")
    public Map<String, Object> batchExist(@RequestBody Map<String, Object> body) {
        List<String> ids = List.of();
        if (body != null && body.get("ids") instanceof List<?> rawList) {
            ids = rawList.stream().map(String::valueOf).toList();
        }
        List<String> existing = permissionDatasetService.batchExist(ids);
        return Map.of("list", existing);
    }
}
