package io.dataease.fork.platform;

import io.dataease.dataset.manage.DatasetSQLManage;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.DsTypeDTO;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 达梦/金仓：按平台 compatMode 覆盖标识符引号。
 * Spring @Primary 接管基类 Bean 所必需的子类（框架约束，非随意拆文件）。
 */
@Component("datasetSQLManage")
@Primary
public class PlatformDatasetSQLManage extends DatasetSQLManage {

    @Override
    protected DsTypeDTO getDatasourceType(Map<Long, DatasourceSchemaDTO> dsMap, Long datasourceId) {
        DsTypeDTO dto = super.getDatasourceType(dsMap, datasourceId);
        if (dto == null || !PlatformDatasourceBridge.Compat.supports(dto.getType())) {
            return dto;
        }
        DatasourceSchemaDTO schema = dsMap == null ? null : dsMap.get(datasourceId);
        String configuration = schema == null ? null : schema.getConfiguration();
        String defaultMode = PlatformDatasourceBridge.Compat.defaultFor(dto.getType());
        PlatformDatasourceBridge.Compat.applyQuoting(
                dto,
                PlatformDatasourceBridge.Compat.fromConfiguration(configuration, defaultMode),
                defaultMode);
        return dto;
    }
}
