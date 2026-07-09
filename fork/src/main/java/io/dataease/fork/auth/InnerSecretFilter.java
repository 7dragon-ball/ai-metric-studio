package io.dataease.fork.auth;



import jakarta.servlet.Filter;

import jakarta.servlet.FilterChain;

import jakarta.servlet.ServletException;

import jakarta.servlet.ServletRequest;

import jakarta.servlet.ServletResponse;

import jakarta.servlet.http.HttpServletRequest;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

import java.nio.charset.StandardCharsets;

import org.apache.commons.lang3.StringUtils;

import org.springframework.http.MediaType;



/**

 * /inner/** 路由校验固定共享密钥（与 ai-platform 一致）。

 */

public class InnerSecretFilter implements Filter {



    @Override

    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)

            throws IOException, ServletException {

        HttpServletRequest request = (HttpServletRequest) servletRequest;

        HttpServletResponse response = (HttpServletResponse) servletResponse;



        if (!isInnerPath(request.getRequestURI())) {

            chain.doFilter(servletRequest, servletResponse);

            return;

        }



        String provided = request.getHeader(ForkInnerAuth.INNER_SECRET_HEADER);

        if (StringUtils.isNotBlank(provided) && ForkInnerAuth.INNER_SECRET.equals(provided.trim())) {

            chain.doFilter(servletRequest, servletResponse);

            return;

        }



        writeForbidden(response, "Inner API 未授权");

    }



    static boolean isInnerPath(String uri) {

        if (StringUtils.isBlank(uri)) {

            return false;

        }

        String path = uri;

        String contextPath = "/api/ai-metric-studio";

        if (path.startsWith(contextPath)) {

            path = path.substring(contextPath.length());

        }

        if (path.startsWith("/de2api")) {

            path = path.substring("/de2api".length());

        }

        return path.startsWith("/inner/");

    }



    private void writeForbidden(HttpServletResponse response, String message) throws IOException {

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);

        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        response.getWriter().write("{\"code\":403,\"message\":\"" + message + "\",\"data\":null}");

    }

}

