package io.dataease.fork.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Fork 扩展 API 文档（platform/datasets/inner 等），默认关闭。
 * DataEase 原生分组见 sdk {@code SwaggerConfig}；本组专用于排查 bind/404 等 Fork 路由。
 */
@Configuration
@ConditionalOnProperty(prefix = "ms.swagger", name = "enabled", havingValue = "true")
public class ForkSwaggerConfig {

    @Bean
    public GroupedOpenApi forkMetricStudioApi() {
        return GroupedOpenApi.builder()
                .group("fork-metric-studio")
                .displayName("Fork 指标开发扩展")
                .packagesToScan("io.dataease.fork")
                .addOpenApiCustomizer(openApi -> openApi.info(new Info()
                        .title("AI Metric Studio Fork API")
                        .description("platform/datasources/bind、datasets/publish、inner 等扩展接口（无 /de2api 前缀）")
                        .version("1.0")))
                .build();
    }
}
