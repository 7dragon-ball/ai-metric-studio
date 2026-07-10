package io.dataease;

import io.dataease.auth.filter.FilterConfig;
import io.dataease.fork.config.BuiltinLicenseComponentExcludeFilter;
import io.dataease.fork.config.CalciteProviderOnlyExcludeFilter;
import io.dataease.fork.config.ForkAutoConfiguration;
import io.dataease.listener.EhCacheStartListener;
import io.dataease.mybatisplus.MyBatisPlusPaginationInnerConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.quartz.QuartzAutoConfiguration;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = {QuartzAutoConfiguration.class, FlywayAutoConfiguration.class})
@ComponentScan(
        basePackages = "io.dataease",
        excludeFilters = {
                @ComponentScan.Filter(
                        type = FilterType.CUSTOM,
                        classes = CalciteProviderOnlyExcludeFilter.class
                ),
                @ComponentScan.Filter(
                        type = FilterType.ASSIGNABLE_TYPE,
                        classes = FilterConfig.class
                ),
                @ComponentScan.Filter(
                        type = FilterType.ASSIGNABLE_TYPE,
                        classes = MyBatisPlusPaginationInnerConfig.class
                ),
                @ComponentScan.Filter(
                        type = FilterType.CUSTOM,
                        classes = BuiltinLicenseComponentExcludeFilter.class
                )
        }
)
@EnableCaching
@EnableScheduling
@Import(ForkAutoConfiguration.class)
public class CoreApplication {

    public static void main(String[] args) {
        System.setProperty("AMAZON_REDSHIFT_JDBC_INI_FILE", "null");
        System.setProperty("user.home", "null");
        System.setProperty("java.io.tmpdir", "null");
        SpringApplication context = new SpringApplication(CoreApplication.class);
        context.addInitializers(new EhCacheStartListener());
        context.run(args);
    }
}
