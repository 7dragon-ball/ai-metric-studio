package io.dataease.fork.config;

import io.dataease.dataset.manage.DatasetDataManage;
import io.dataease.datasource.provider.CalciteProvider;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;

/**
 * 排除 core 中由 fork @Primary 子类接管的 Bean（精确类名匹配，不含子类）。
 * <ul>
 *   <li>{@link CalciteProvider} → {@code PlatformCalciteProvider}</li>
 *   <li>{@link DatasetDataManage} → {@code PlatformDatasetDataManage}（避免 @Resource 按名注入命中基类）</li>
 * </ul>
 */
public class CalciteProviderOnlyExcludeFilter implements TypeFilter {

    private static final String CALCITE_PROVIDER = CalciteProvider.class.getName();
    private static final String DATASET_DATA_MANAGE = DatasetDataManage.class.getName();

    @Override
    public boolean match(MetadataReader metadataReader, MetadataReaderFactory metadataReaderFactory) {
        String className = metadataReader.getClassMetadata().getClassName();
        return CALCITE_PROVIDER.equals(className) || DATASET_DATA_MANAGE.equals(className);
    }
}
