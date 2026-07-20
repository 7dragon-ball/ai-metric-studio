package io.dataease.fork.config;

import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.dataset.manage.DatasetSQLManage;
import io.dataease.datasource.provider.CalciteProvider;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;

/**
 * 排除 core 中由 fork @Primary 子类接管的 Bean（精确类名匹配，不含子类）。
 * <ul>
 *   <li>{@link CalciteProvider} → {@code PlatformCalciteProvider}</li>
 *   <li>{@link DatasetDataManage} → {@code PlatformDatasetDataManage}</li>
 *   <li>{@link DatasetSQLManage} → {@code PlatformDatasetSQLManage}</li>
 * </ul>
 */
public class CalciteProviderOnlyExcludeFilter implements TypeFilter {

    private static final String CALCITE_PROVIDER = CalciteProvider.class.getName();
    private static final String DATASET_DATA_MANAGE = DatasetDataManage.class.getName();
    private static final String DATASET_SQL_MANAGE = DatasetSQLManage.class.getName();

    @Override
    public boolean match(MetadataReader metadataReader, MetadataReaderFactory metadataReaderFactory) {
        String className = metadataReader.getClassMetadata().getClassName();
        return CALCITE_PROVIDER.equals(className)
                || DATASET_DATA_MANAGE.equals(className)
                || DATASET_SQL_MANAGE.equals(className);
    }
}
