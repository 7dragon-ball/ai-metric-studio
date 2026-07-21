package io.dataease.fork.permission;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.dataease.dataset.dao.auto.entity.CoreDatasetGroup;
import io.dataease.dataset.dao.auto.mapper.CoreDatasetGroupMapper;
import io.dataease.fork.context.DataPermissionContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class PermissionDatasetService {

    private final CoreDatasetGroupMapper datasetGroupMapper;
    private final JdbcTemplate jdbcTemplate;

    public PermissionDatasetService(CoreDatasetGroupMapper datasetGroupMapper, JdbcTemplate jdbcTemplate) {
        this.datasetGroupMapper = datasetGroupMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> page(int pageNo, int pageSize, String name) {
        DataPermissionContext.disableFilter();
        try {
            QueryWrapper<CoreDatasetGroup> wrapper = new QueryWrapper<>();
            wrapper.eq("node_type", "dataset");
            if (StringUtils.isNotBlank(name)) {
                wrapper.like("name", name.trim());
            }
            wrapper.orderByDesc("create_time");

            Page<CoreDatasetGroup> page = datasetGroupMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
            List<Map<String, Object>> list = new ArrayList<>();
            for (CoreDatasetGroup item : page.getRecords()) {
                Map<String, Object> row = new HashMap<>();
                // 必须用字符串：雪花 Long 超过 JS Number.MAX_SAFE_INTEGER，JSON 数字会丢精度
                row.put("id", item.getId() == null ? null : String.valueOf(item.getId()));
                row.put("name", item.getName());
                row.put("createBy", item.getCreateBy());
                row.put("creator", item.getCreateBy());
                row.put("nodeType", item.getNodeType());
                list.add(row);
            }

            Map<String, Object> result = new HashMap<>();
            result.put("list", list);
            result.put("total", page.getTotal());
            return result;
        } finally {
            DataPermissionContext.clear();
        }
    }

    public List<String> batchExist(List<String> ids) {
        DataPermissionContext.disableFilter();
        try {
            return batchExistInternal(ids);
        } finally {
            DataPermissionContext.clear();
        }
    }

    private List<String> batchExistInternal(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> longIds = new ArrayList<>();
        for (String id : ids) {
            if (StringUtils.isBlank(id)) {
                continue;
            }
            try {
                longIds.add(Long.parseLong(id.trim()));
            } catch (NumberFormatException ignored) {
                // skip invalid id
            }
        }
        if (longIds.isEmpty()) {
            return List.of();
        }

        String placeholders = String.join(",", java.util.Collections.nCopies(longIds.size(), "?"));
        String sql = "SELECT id::text FROM core_dataset_group WHERE id IN (" + placeholders + ")";
        return jdbcTemplate.queryForList(sql, String.class, longIds.toArray());
    }
}
