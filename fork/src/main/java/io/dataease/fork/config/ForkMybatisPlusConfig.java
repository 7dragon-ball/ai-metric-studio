package io.dataease.fork.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import io.dataease.mybatisplus.BooleanSmallintTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.TypeHandlerRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 元数据库已切 PostgreSQL，覆盖 sdk 中写死的 DbType.MYSQL 分页方言。
 */
@Configuration
public class ForkMybatisPlusConfig {

    @Bean
    @Primary
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    /**
     * PG 元库中 0/1 列类型不统一：checked 等为 smallint，is_cross 等为 boolean。
     * 仅按 JDBC 数值类型注册，避免覆盖默认 BooleanTypeHandler；smallint 列靠实体 @TableField 或 eq(col, 1)。
     */
    @Bean
    public ConfigurationCustomizer booleanSmallintConfigurationCustomizer() {
        return configuration -> {
            TypeHandlerRegistry registry = configuration.getTypeHandlerRegistry();
            BooleanSmallintTypeHandler handler = new BooleanSmallintTypeHandler();
            registry.register(Boolean.class, JdbcType.SMALLINT, handler);
            registry.register(boolean.class, JdbcType.SMALLINT, handler);
            registry.register(Boolean.class, JdbcType.TINYINT, handler);
            registry.register(boolean.class, JdbcType.TINYINT, handler);
            registry.register(Boolean.class, JdbcType.INTEGER, handler);
            registry.register(boolean.class, JdbcType.INTEGER, handler);
            registry.register(Boolean.class, JdbcType.BIT, handler);
            registry.register(boolean.class, JdbcType.BIT, handler);
        };
    }
}
