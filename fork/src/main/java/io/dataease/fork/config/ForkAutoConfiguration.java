package io.dataease.fork.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@ComponentScan("io.dataease.fork")
@EnableConfigurationProperties(ForkProperties.class)
@EnableScheduling
@EnableAspectJAutoProxy
@PropertySource(value = "classpath:application-ai-metric-studio.yml", factory = YamlPropertySourceFactory.class, ignoreResourceNotFound = true)
public class ForkAutoConfiguration {
}
