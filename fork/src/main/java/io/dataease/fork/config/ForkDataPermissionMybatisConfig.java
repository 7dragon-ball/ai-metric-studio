package io.dataease.fork.config;

import io.dataease.fork.security.DataPermissionInterceptor;
import java.util.List;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.stereotype.Component;

/**
 * 显式将 DataPermissionInterceptor 注册到所有 SqlSessionFactory（避免仅 @Component 未生效）。
 */
@Component
public class ForkDataPermissionMybatisConfig implements ApplicationListener<ContextRefreshedEvent> {

    private static final Logger log = LoggerFactory.getLogger(ForkDataPermissionMybatisConfig.class);

    private final DataPermissionInterceptor dataPermissionInterceptor;
    private final List<SqlSessionFactory> sqlSessionFactories;
    private volatile boolean registered;

    public ForkDataPermissionMybatisConfig(
            DataPermissionInterceptor dataPermissionInterceptor,
            @Autowired(required = false) List<SqlSessionFactory> sqlSessionFactories) {
        this.dataPermissionInterceptor = dataPermissionInterceptor;
        this.sqlSessionFactories = sqlSessionFactories != null ? sqlSessionFactories : List.of();
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (registered || sqlSessionFactories.isEmpty()) {
            return;
        }
        for (SqlSessionFactory factory : sqlSessionFactories) {
            boolean exists = factory.getConfiguration().getInterceptors().stream()
                    .anyMatch(interceptor -> interceptor instanceof DataPermissionInterceptor);
            if (!exists) {
                factory.getConfiguration().addInterceptor(dataPermissionInterceptor);
                log.info("Registered DataPermissionInterceptor on SqlSessionFactory");
            }
        }
        registered = true;
    }
}
