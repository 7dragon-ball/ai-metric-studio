package io.dataease.fork.permission;

import io.dataease.exception.DEException;
import io.dataease.fork.context.ForkRequestContext;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("permission/dataset")
public class PermissionDatasetController {

    private final PermissionDatasetService permissionDatasetService;

    public PermissionDatasetController(PermissionDatasetService permissionDatasetService) {
        this.permissionDatasetService = permissionDatasetService;
    }

    @PostMapping("/page")
    public Map<String, Object> page(@RequestBody(required = false) Map<String, Object> body) {
        if (ForkRequestContext.getLevel() < 1) {
            DEException.throwException("无权限访问数据集列表");
        }
        int pageNo = 1;
        int pageSize = 10;
        try {
            if (body != null && body.get("pageNo") != null) {
                pageNo = Integer.parseInt(String.valueOf(body.get("pageNo")));
            }
            if (body != null && body.get("pageSize") != null) {
                pageSize = Integer.parseInt(String.valueOf(body.get("pageSize")));
            }
        } catch (NumberFormatException ex) {
            DEException.throwException("分页参数无效");
        }
        if (pageNo < 1) {
            pageNo = 1;
        }
        if (pageSize < 1) {
            pageSize = 10;
        } else if (pageSize > 200) {
            pageSize = 200;
        }
        String name = body != null && body.get("name") != null ? String.valueOf(body.get("name")) : null;
        return permissionDatasetService.page(pageNo, pageSize, name);
    }
}
