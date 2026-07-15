package io.dataease.fork.config;

import io.dataease.job.schedule.Schedular;
import io.dataease.listener.ChartFilterDynamicListener;
import io.dataease.listener.ChartFilterMergeListener;
import io.dataease.listener.DatasetCrossListener;
import io.dataease.listener.TemplateInitListener;
import io.dataease.listener.VisualizationInitListener;
import io.dataease.listener.XpackTaskStarter;
import jakarta.servlet.Filter;
import java.util.Set;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metric Studio 使用 license-agent 做授权，关闭 DataEase 内置 license 表校验（LicSk / XpackTaskStarter 等）。
 */
@Configuration
public class ForkLicenseCompatConfiguration {

    private static final String BUILTIN_LICENSE_FILTER_PREFIX = "io.dataease.license.config.Lic";

    private static final Set<String> DISABLED_BEAN_CLASSES = Set.of(
            XpackTaskStarter.class.getName(),
            TemplateInitListener.class.getName(),
            VisualizationInitListener.class.getName(),
            ChartFilterMergeListener.class.getName(),
            ChartFilterDynamicListener.class.getName(),
            DatasetCrossListener.class.getName(),
            Schedular.class.getName()
    );

    @Bean
    public static BeanDefinitionRegistryPostProcessor disableUnusedDataEaseStartupBeans() {
        return new BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                for (String name : registry.getBeanDefinitionNames()) {
                    String className = registry.getBeanDefinition(name).getBeanClassName();
                    if (className == null) {
                        continue;
                    }
                    if (DISABLED_BEAN_CLASSES.contains(className)
                            || className.startsWith(BUILTIN_LICENSE_FILTER_PREFIX)) {
                        registry.removeBeanDefinition(name);
                    }
                }
            }
        };
    }

    /**
     * 禁用：LicSk 内置 license Filter；DataEase TokenFilter / CommunityTokenFilter
     *（TokenFilter 不放行 PUT，且会与平台鉴权 Filter 抢 servlet name）。
     */
    @Bean
    public static BeanPostProcessor disableBuiltinLicenseFilterRegistration() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (!(bean instanceof FilterRegistrationBean<?> registration)) {
                    return bean;
                }
                Filter filter = registration.getFilter();
                if (filter == null) {
                    return bean;
                }
                String className = filter.getClass().getName();
                if (isBuiltinLicenseFilter(className) || isDataEaseTokenFilter(className)) {
                    registration.setEnabled(false);
                }
                return bean;
            }
        };
    }

    private static boolean isBuiltinLicenseFilter(String className) {
        return className != null && className.startsWith(BUILTIN_LICENSE_FILTER_PREFIX);
    }

    private static boolean isDataEaseTokenFilter(String className) {
        return "io.dataease.auth.filter.TokenFilter".equals(className)
                || "io.dataease.auth.filter.CommunityTokenFilter".equals(className);
    }
}
