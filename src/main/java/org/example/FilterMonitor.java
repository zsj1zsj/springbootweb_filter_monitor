package org.example;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.core.ApplicationFilterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class FilterMonitor implements Filter {
    private static final Logger logger = LoggerFactory.getLogger(FilterMonitor.class);

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        long startTime = System.currentTimeMillis();
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        String requestURI = httpRequest.getRequestURI();
        String method = httpRequest.getMethod();

        logger.info("Starting filter chain for {} request to {}", method, requestURI);

        // 包装 FilterChain 以监控每个 Filter 的执行
        MonitoredFilterChain monitoredChain = new MonitoredFilterChain(chain);
        try {
            monitoredChain.doFilter(request, response);
        } finally {
            long totalDuration = System.currentTimeMillis() - startTime;
            logger.info("Completed filter chain for {} request to {} in {} ms", method, requestURI, totalDuration);
            // 输出每个 Filter 的执行时间
            monitoredChain.getFilterTimings().forEach((filterName, duration) ->
                    logger.info("Filter {} took {} ms", filterName, duration));
        }
    }

    // 内部类，用于监控 FilterChain 中每个 Filter 的执行
    private static class MonitoredFilterChain implements FilterChain {
        private final FilterChain delegate;
        private final Map<String, Long> filterTimings = new LinkedHashMap<>();
        private int currentIndex = 0;
        private ApplicationFilterConfig[] filterConfigs;

        public MonitoredFilterChain(FilterChain delegate) {
            this.delegate = delegate;
            // 初始化时获取所有 Filter
            try {
                Field filtersField = delegate.getClass().getDeclaredField("filters");
                filtersField.setAccessible(true);
                filterConfigs = (ApplicationFilterConfig[]) filtersField.get(delegate);
            } catch (NoSuchFieldException | IllegalAccessException e) {
                logger.error("Failed to access filters field", e);
                filterConfigs = new ApplicationFilterConfig[0];
            }
        }

        @Override
        public void doFilter(ServletRequest request, ServletResponse response)
                throws IOException, ServletException {
            if (currentIndex < filterConfigs.length && filterConfigs[currentIndex] != null) {
                ApplicationFilterConfig filterConfig = filterConfigs[currentIndex];
                try {
                    // 获取 Filter 实例
                    Field filterField = ApplicationFilterConfig.class.getDeclaredField("filter");
                    filterField.setAccessible(true);
                    Filter currentFilter = (Filter) filterField.get(filterConfig);
                    String filterName = currentFilter != null ? currentFilter.getClass().getSimpleName() : "UnknownFilter";

                    // 记录输入参数
                    logInputParameters(request, filterName);

                    long startTime = System.currentTimeMillis();
                    currentIndex++; // 递增索引以处理下一个 Filter
                    currentFilter.doFilter(request, response, this); // 继续链中的下一个 Filter

                    long duration = System.currentTimeMillis() - startTime;
                    filterTimings.put(filterName, duration);

                    // 记录输出参数
                    logOutputParameters(response, filterName);
                } catch (NoSuchFieldException | IllegalAccessException e) {
                    logger.error("Failed to access filter instance for {}", filterConfig.getFilterName(), e);
                    currentIndex++;
                    doFilter(request, response); // 继续处理下一个 Filter
                }
            } else {
                // 没有更多 Filter，调用原始链的末尾（通常是 Servlet）
                delegate.doFilter(request, response);
            }
        }

        private void logInputParameters(ServletRequest request, String filterName) {
            if (request instanceof HttpServletRequest httpRequest) {
                StringBuilder params = new StringBuilder();
                params.append("Method=").append(httpRequest.getMethod()).append(", ");
                params.append("URI=").append(httpRequest.getRequestURI()).append(", ");
                params.append("QueryString=").append(httpRequest.getQueryString() != null ? httpRequest.getQueryString() : "none").append(", ");
                params.append("Headers={");
                Collections.list(httpRequest.getHeaderNames()).forEach(header ->
                        params.append(header).append("=").append(httpRequest.getHeader(header)).append(", "));
                if (params.toString().endsWith(", ")) {
                    params.setLength(params.length() - 2); // 移除末尾逗号
                }
                params.append("}");
                logger.info("Filter {} input: {}", filterName, params);
            } else {
                logger.info("Filter {} input: Non-HTTP request", filterName);
            }
        }

        private void logOutputParameters(ServletResponse response, String filterName) {
            if (response instanceof HttpServletResponse httpResponse) {
                StringBuilder params = new StringBuilder();
                params.append("Status=").append(httpResponse.getStatus()).append(", ");
                params.append("ContentType=").append(httpResponse.getContentType() != null ? httpResponse.getContentType() : "none").append(", ");
                params.append("Headers={");
                httpResponse.getHeaderNames().forEach(header ->
                        params.append(header).append("=").append(httpResponse.getHeader(header)).append(", "));
                if (params.toString().endsWith(", ")) {
                    params.setLength(params.length() - 2); // 移除末尾逗号
                }
                params.append("}");
                logger.info("Filter {} output: {}", filterName, params);
            } else {
                logger.info("Filter {} output: Non-HTTP response", filterName);
            }
        }

        public Map<String, Long> getFilterTimings() {
            return filterTimings;
        }
    }
}