package io.dataease.fork.platform;

import io.dataease.extensions.datasource.dto.DatasetTableDTO;
import io.dataease.extensions.datasource.dto.DatasetTableFieldDTO;
import io.dataease.api.dataset.union.DatasetTableInfoDTO;
import io.dataease.constant.SQLConstants;
import io.dataease.dataset.constant.DatasetTableType;
import io.dataease.dataset.manage.DatasetCacheManage;
import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.datasource.dao.auto.entity.CoreDatasource;
import io.dataease.datasource.manage.DataSourceManage;
import io.dataease.exception.DEException;
import io.dataease.extensions.datasource.dto.DatasourceRequest;
import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.TableField;
import io.dataease.extensions.datasource.factory.ProviderFactory;
import io.dataease.extensions.datasource.provider.Provider;
import io.dataease.i18n.Translator;
import io.dataease.utils.BeanUtils;
import io.dataease.utils.JsonUtil;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 平台映射数据源：DB 表字段元数据走 ai-platform inner API，不经过 Calcite/SQL 方言转换。
 */
@Component("datasetDataManage")
@Primary
public class PlatformDatasetDataManage extends DatasetDataManage {

    private final PlatformDatasourceBridge platformBridge;

    @Resource
    private DataSourceManage dataSourceManage;

    @Resource
    private DatasetCacheManage datasetCacheManage;

    public PlatformDatasetDataManage(PlatformDatasourceBridge platformBridge) {
        this.platformBridge = platformBridge;
    }

    @Override
    public List<DatasetTableFieldDTO> getTableFields(DatasetTableDTO datasetTableDTO) throws Exception {
        if (isPlatformDbTableRequest(datasetTableDTO)) {
            return fetchPlatformDbTableFields(datasetTableDTO);
        }
        return super.getTableFields(datasetTableDTO);
    }

    private boolean isPlatformDbTableRequest(DatasetTableDTO datasetTableDTO) {
        if (datasetTableDTO == null
                || datasetTableDTO.getDatasourceId() == null
                || !StringUtils.equalsIgnoreCase(datasetTableDTO.getType(), DatasetTableType.DB)) {
            return false;
        }
        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(datasetTableDTO.getDatasourceId());
        if (coreDatasource == null) {
            return false;
        }
        return platformBridge.isPlatformMappedDatasource(coreDatasource.getName(), coreDatasource.getConfiguration());
    }

    private List<DatasetTableFieldDTO> fetchPlatformDbTableFields(DatasetTableDTO datasetTableDTO) throws Exception {
        DatasetTableInfoDTO tableInfoDTO = JsonUtil.parseObject(datasetTableDTO.getInfo(), DatasetTableInfoDTO.class);
        datasetCacheManage.validateTable(datasetTableDTO.getDatasourceId(), tableInfoDTO.getTable());

        CoreDatasource coreDatasource = dataSourceManage.getCoreDatasource(datasetTableDTO.getDatasourceId());
        if (coreDatasource == null) {
            DEException.throwException(Translator.get("i18n_invalid_ds"));
        }
        if (StringUtils.isNotEmpty(coreDatasource.getStatus()) && "Error".equalsIgnoreCase(coreDatasource.getStatus())) {
            DEException.throwException(Translator.get("i18n_invalid_ds"));
        }

        DatasourceSchemaDTO datasourceSchemaDTO = new DatasourceSchemaDTO();
        BeanUtils.copyBean(datasourceSchemaDTO, coreDatasource);
        datasourceSchemaDTO.setSchemaAlias(String.format(SQLConstants.SCHEMA, datasourceSchemaDTO.getId()));

        Provider provider = ProviderFactory.getProvider(coreDatasource.getType());
        DatasourceRequest datasourceRequest = new DatasourceRequest();
        datasourceRequest.setIsCross(datasetTableDTO.getIsCross());
        datasourceRequest.setDsList(Map.of(datasourceSchemaDTO.getId(), datasourceSchemaDTO));
        datasourceRequest.setTable(tableInfoDTO.getTable());

        List<TableField> tableFields = provider.fetchTableField(datasourceRequest);
        return transFields(tableFields, true);
    }
}
