package io.dataease.fork.config;

import io.dataease.fork.auth.InnerSecretFilter;
import io.dataease.fork.auth.PlatformPermissionClient;
import io.dataease.fork.auth.PlatformTokenFilter;
import io.dataease.fork.license.LicenseAgentClient;
import io.dataease.fork.license.LicenseFilter;
import jakarta.servlet.Filter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ForkFilterConfig {

    @Bean
    public InnerSecretFilter innerSecretFilter() {
        return new InnerSecretFilter();
    }

    @Bean
    public FilterRegistrationBean<InnerSecretFilter> innerSecretFilterRegistration(InnerSecretFilter filter) {
        FilterRegistrationBean<InnerSecretFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("innerSecretFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE - 5);
        return registration;
    }

    @Bean
    public PlatformTokenFilter platformTokenFilter(
            ForkProperties properties, PlatformPermissionClient permissionClient) {
        return new PlatformTokenFilter(properties, permissionClient);
    }

    @Bean
    public LicenseFilter licenseFilter(LicenseAgentClient licenseAgentClient) {
        return new LicenseFilter(licenseAgentClient);
    }

    @Bean
    public FilterRegistrationBean<PlatformTokenFilter> platformTokenFilterRegistration(PlatformTokenFilter filter) {
        FilterRegistrationBean<PlatformTokenFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("tokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<LicenseFilter> licenseFilterRegistration(LicenseFilter filter) {
        FilterRegistrationBean<LicenseFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("licenseFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<Filter> communityTokenFilterRegistration() {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter((request, response, chain) -> chain.doFilter(request, response));
        registration.addUrlPatterns("/*");
        registration.setName("communityTokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        registration.setEnabled(false);
        return registration;
    }
}
