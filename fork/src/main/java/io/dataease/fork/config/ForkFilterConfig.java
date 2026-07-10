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
    public FilterRegistrationBean<InnerSecretFilter> innerSecretFilterRegistration() {
        FilterRegistrationBean<InnerSecretFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new InnerSecretFilter());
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
    public FilterRegistrationBean<PlatformTokenFilter> platformTokenFilterRegistration(PlatformTokenFilter filter) {
        FilterRegistrationBean<PlatformTokenFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setName("tokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<LicenseFilter> licenseFilterRegistration(
            LicenseAgentClient licenseAgentClient, ForkProperties forkProperties) {
        FilterRegistrationBean<LicenseFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new LicenseFilter(licenseAgentClient, forkProperties));
        registration.addUrlPatterns("/*");
        registration.setName("metricStudioLicenseFilter");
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
