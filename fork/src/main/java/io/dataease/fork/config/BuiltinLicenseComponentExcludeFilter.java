package io.dataease.fork.config;

import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;

/**
 * 排除 DataEase 内置 license 过滤器（LicSk 等），Metric Studio 使用 fork 的 license-agent 校验。
 */
public class BuiltinLicenseComponentExcludeFilter implements TypeFilter {

    private static final String PREFIX = "io.dataease.license.config.Lic";

    @Override
    public boolean match(MetadataReader metadataReader, MetadataReaderFactory metadataReaderFactory) {
        return metadataReader.getClassMetadata().getClassName().startsWith(PREFIX);
    }
}
