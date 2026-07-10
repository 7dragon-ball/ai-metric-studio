package io.dataease.fork.config;

import io.dataease.datasource.provider.CalciteProvider;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;

/**
 * 仅排除 core {@link CalciteProvider}，保留 {@code PlatformCalciteProvider} 等子类注册。
 */
public class CalciteProviderOnlyExcludeFilter implements TypeFilter {

    @Override
    public boolean match(MetadataReader metadataReader, MetadataReaderFactory metadataReaderFactory) {
        return CalciteProvider.class.getName().equals(metadataReader.getClassMetadata().getClassName());
    }
}
