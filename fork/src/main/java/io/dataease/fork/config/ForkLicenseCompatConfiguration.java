package io.dataease.fork.config;

import io.dataease.listener.XpackTaskStarter;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metric Studio 使用 license-agent（product=simple-etl）做运行时授权，
 * 关闭 DataEase 内置企业版启动任务，避免依赖本地 license 表做 validate。
 */
@Configuration
public class ForkLicenseCompatConfiguration {

    @Bean
    public static BeanDefinitionRegistryPostProcessor disableXpackTaskStarter() {
        return new BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                for (String name : registry.getBeanDefinitionNames()) {
                    String className = registry.getBeanDefinition(name).getBeanClassName();
                    if (XpackTaskStarter.class.getName().equals(className)) {
                        registry.removeBeanDefinition(name);
                    }
                }
            }
        };
    }
}
