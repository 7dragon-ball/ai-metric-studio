package io.dataease.fork.platform;

import io.dataease.fork.publish.DatasetPublishRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("platform")
public class PlatformProxyController {

    private final PlatformDatasourceService datasourceService;
    private final PlatformHttpClient platformHttp;
    private final DatasetPublishRepository publishRepository;

    public PlatformProxyController(
            PlatformDatasourceService datasourceService,
            PlatformHttpClient platformHttp,
            DatasetPublishRepository publishRepository) {
        this.datasourceService = datasourceService;
        this.platformHttp = platformHttp;
        this.publishRepository = publishRepository;
    }

    @GetMapping("/topic-sets")
    public List<Map<String, Object>> listTopicSets() {
        return platformHttp.listTopicSets();
    }

    @PostMapping("/datasources/bind")
    public Map<String, Object> bindDatasource(@RequestBody Map<String, Object> body) {
        Long platformDsId = body.get("platformDsId") == null
                ? null
                : Long.parseLong(String.valueOf(body.get("platformDsId")));
        String name = body.get("name") == null ? null : String.valueOf(body.get("name"));
        return datasourceService.bindPlatformDatasource(platformDsId, name);
    }

    /** 编辑数据集侧栏回填：按 fork 数据源 id 解析 platformDsId */
    @GetMapping("/datasources/by-fork/{forkDsId}")
    public Map<String, Object> resolveByFork(@PathVariable("forkDsId") Long forkDsId) {
        return datasourceService.resolveByForkId(forkDsId);
    }

    @GetMapping("/datasources/{platformDsId}/tables")
    public List<Map<String, Object>> listTables(
            @PathVariable("platformDsId") Long platformDsId,
            @RequestParam(value = "tableName", required = false) String tableName) {
        return datasourceService.listTables(platformDsId, tableName);
    }

    @GetMapping("/datasources/{platformDsId}/columns")
    public List<Map<String, Object>> listColumns(
            @PathVariable("platformDsId") Long platformDsId,
            @RequestParam("tableName") String tableName) {
        return datasourceService.listColumns(platformDsId, tableName);
    }

    @GetMapping("/datasets/{datasetId}/publish-meta")
    public Map<String, Object> publishMeta(@PathVariable("datasetId") Long datasetId) {
        return publishRepository.findPublishMeta(datasetId).orElse(new HashMap<>());
    }
}
