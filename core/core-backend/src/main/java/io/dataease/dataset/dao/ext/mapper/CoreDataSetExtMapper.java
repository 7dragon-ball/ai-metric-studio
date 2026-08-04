package io.dataease.dataset.dao.ext.mapper;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.dataease.api.dataset.vo.DataSetBarVO;
import io.dataease.dataset.dao.ext.po.DataSetNodePO;
import io.dataease.model.BusiNodeRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CoreDataSetExtMapper {

    @Select("""
            select id, name, node_type, pid, publish_status, topic_set_ds_id, sync_status,
                   case when sync_status = 'failed' then
                       (select error_msg from core_dataset_sync_log where dataset_id = core_dataset_group.id order by start_time desc limit 1)
                   else null end as sync_error
            from core_dataset_group
            ${ew.customSqlSegment}
            """)
    List<DataSetNodePO> query(@Param("ew") QueryWrapper queryWrapper);

    @Select("""
            select count(*) from core_dataset_group
            where id = #{id}
              and (publish_status = 'published' or topic_set_ds_id is not null)
            """)
    int countPublished(@Param("id") Long id);

    @Select("select id, name, node_type, create_by, create_time, update_by, last_update_time, is_cross from core_dataset_group where id = #{id}")
    DataSetBarVO queryBarInfo(@Param("id") Long id);
}
