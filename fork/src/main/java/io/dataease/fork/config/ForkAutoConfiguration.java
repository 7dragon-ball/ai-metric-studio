package io.dataease.fork.config;

import io.dataease.datasource.provider.CalciteProvider;
import io.dataease.fork.platform.PlatformCalciteProvider;
import io.dataease.fork.platform.PlatformDatasourceBridge;
import io.dataease.fork.platform.PlatformMetadataClient;
import io.dataease.utils.LogUtil;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@ComponentScan("io.dataease.fork")
@EnableConfigurationProperties(ForkProperties.class)
@EnableScheduling
@EnableAspectJAutoProxy
@PropertySource(value = "classpath:application-ai-metric-studio.yml", factory = YamlPropertySourceFactory.class, ignoreResourceNotFound = true)
public class ForkAutoConfiguration {

    /**
     * 显式注册 calciteProvider，避免 CoreApplication 对 CalciteProvider 子类的 ComponentScan 排除导致未加载 Fork 实现。
     */
    @Bean(name = "calciteProvider")
    @Primary
    public CalciteProvider calciteProvider(
            PlatformDatasourceBridge platformBridge,
            PlatformMetadataClient metadataClient,
            io.dataease.datasource.manage.EngineManage engineManage,
            io.dataease.utils.CommonThreadPool commonThreadPool) {
        LogUtil.info("ForkAutoConfiguration: register PlatformCalciteProvider as calciteProvider");
        return new PlatformCalciteProvider(platformBridge, metadataClient, engineManage, commonThreadPool);
    }
}
