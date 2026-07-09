package io.dataease.fork.config;

import io.dataease.job.schedule.Schedular;
import io.dataease.listener.TemplateInitListener;
import io.dataease.listener.VisualizationInitListener;
import io.dataease.listener.XpackTaskStarter;
import java.util.Set;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metric Studio 仅保留数据集能力：关闭 DataEase 企业版任务、仪表板模板/可视化初始化等无关启动逻辑。
 */
@Configuration
public class ForkLicenseCompatConfiguration {

    private static final Set<String> DISABLED_BEAN_CLASSES = Set.of(
            XpackTaskStarter.class.getName(),
            TemplateInitListener.class.getName(),
            VisualizationInitListener.class.getName(),
            Schedular.class.getName()
    );

    @Bean
    public static BeanDefinitionRegistryPostProcessor disableUnusedDataEaseStartupBeans() {
        return new BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                for (String name : registry.getBeanDefinitionNames()) {
                    String className = registry.getBeanDefinition(name).getBeanClassName();
                    if (className != null && DISABLED_BEAN_CLASSES.contains(className)) {
                        registry.removeBeanDefinition(name);
                    }
                }
            }
        };
    }
}
