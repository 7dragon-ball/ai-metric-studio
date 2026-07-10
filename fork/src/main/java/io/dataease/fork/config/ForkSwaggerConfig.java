package io.dataease.fork.config;

import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Fork 扩展 API 文档（platform/datasets 等），默认关闭。
 * 与 DataEase {@code SwaggerConfig} 分组风格一致；不扫描 inner（避免 schema 生成 400）。
 */
@Configuration
@ConditionalOnProperty(prefix = "ms.swagger", name = "enabled", havingValue = "true")
public class ForkSwaggerConfig {

    @Bean
    public GroupedOpenApi forkMetricStudioApi() {
        return GroupedOpenApi.builder()
                .group("9-fork")
                .displayName("Fork Extensions")
                .pathsToMatch(
                        "/platform/**",
                        "/datasets/**",
                        "/permission/**",
                        "/health",
                        "/health/**")
                .build();
    }
}
