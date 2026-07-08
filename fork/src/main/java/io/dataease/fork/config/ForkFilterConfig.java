package io.dataease.fork.config;

import io.dataease.fork.auth.PlatformTokenFilter;
import io.dataease.fork.license.LicenseFilter;
import jakarta.servlet.Filter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ForkFilterConfig {

    @Bean
    public FilterRegistrationBean<PlatformTokenFilter> platformTokenFilter(PlatformTokenFilter filter) {
        FilterRegistrationBean<PlatformTokenFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("tokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<LicenseFilter> licenseFilter(LicenseFilter filter) {
        FilterRegistrationBean<LicenseFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("licenseFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<Filter> communityTokenFilter() {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter((request, response, chain) -> chain.doFilter(request, response));
        registration.addUrlPatterns("/*");
        registration.setName("communityTokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        registration.setEnabled(false);
        return registration;
    }
}
