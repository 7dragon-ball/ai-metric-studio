package io.dataease.fork.sync;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("datasets")
public class DatasetSyncController {

    private final DatasetSyncService syncService;

    public DatasetSyncController(DatasetSyncService syncService) {
        this.syncService = syncService;
    }

    @GetMapping("/{id}/sync")
    public Map<String, Object> getSync(@PathVariable("id") Long id) {
        return syncService.getSyncConfig(id);
    }

    @PutMapping("/{id}/sync")
    public Map<String, Object> saveSync(@PathVariable("id") Long id, @RequestBody Map<String, Object> body) {
        boolean enabled = Boolean.TRUE.equals(body.get("enabled")) || "1".equals(String.valueOf(body.get("enabled")));
        String cron = body.get("cron") == null ? null : String.valueOf(body.get("cron"));
        return syncService.saveSyncConfig(id, enabled, cron);
    }

    @PostMapping("/{id}/sync/run")
    public Map<String, Object> runSync(@PathVariable("id") Long id) throws Exception {
        return syncService.runSync(id, "manual");
    }

    @GetMapping("/{id}/sync/logs")
    public List<Map<String, Object>> logs(@PathVariable("id") Long id) {
        return syncService.listLogs(id);
    }
}
