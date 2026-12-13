package com.hebao.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * 浏览器直接打开 /actuator/health 时默认携带 Accept: text/html,...,* /*，
 * Spring Boot Actuator 会响应自定义 MIME 类型 application/vnd.spring-boot.actuator.v3+json，
 * 导致浏览器无法直接内联展示。此处对浏览器请求改写为 application/json。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ActuatorBrowserAcceptFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (uri != null
                && uri.startsWith("/actuator")
                && !uri.startsWith("/actuator/prometheus")
                && accept != null
                && accept.contains(MediaType.TEXT_HTML_VALUE)
                && !accept.contains("application/vnd.spring-boot.actuator")) {
            HttpServletRequest wrapped = new HttpServletRequestWrapper(request) {
                @Override
                public String getHeader(String name) {
                    if (HttpHeaders.ACCEPT.equalsIgnoreCase(name)) {
                        return MediaType.APPLICATION_JSON_VALUE;
                    }
                    return super.getHeader(name);
                }

                @Override
                public Enumeration<String> getHeaders(String name) {
                    if (HttpHeaders.ACCEPT.equalsIgnoreCase(name)) {
                        return Collections.enumeration(List.of(MediaType.APPLICATION_JSON_VALUE));
                    }
                    return super.getHeaders(name);
                }
            };
            filterChain.doFilter(wrapped, response);
            return;
        }
        filterChain.doFilter(request, response);
    }
}
