package org.example;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.core.ApplicationFilterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;

public class FilterMonitor implements Filter {
    private static final Logger logger = LoggerFactory.getLogger(FilterMonitor.class);

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest) || !(response instanceof HttpServletResponse)) {
            chain.doFilter(request, response);
            return;
        }

        long startTime = System.currentTimeMillis();
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        String requestURI = httpRequest.getRequestURI();
        String method = httpRequest.getMethod();

        logger.info("Starting filter chain for {} request to {}", method, requestURI);

        MonitoredFilterChain monitoredChain = new MonitoredFilterChain(chain);
        try {
            monitoredChain.doFilter(request, response);
        } finally {
            long totalDuration = System.currentTimeMillis() - startTime;
            logger.info("Completed filter chain for {} request to {} in {} ms", method, requestURI, totalDuration);
            monitoredChain.getFilterTimings().forEach((filterName, duration) ->
                    logger.info("Filter {} took {} ms", filterName, duration));
        }
    }

    private static class MonitoredFilterChain implements FilterChain {
        private final FilterChain delegate;
        private final Map<String, Long> filterTimings = new LinkedHashMap<>();
        private int currentIndex = 0;
        private ApplicationFilterConfig[] filterConfigs;
        private static final Field FILTERS_FIELD;
        private static final Field FILTER_FIELD;

        static {
            try {
                FILTERS_FIELD = Class.forName("org.apache.catalina.core.ApplicationFilterChain").getDeclaredField("filters");
                FILTERS_FIELD.setAccessible(true);
                FILTER_FIELD = ApplicationFilterConfig.class.getDeclaredField("filter");
                FILTER_FIELD.setAccessible(true);
            } catch (NoSuchFieldException | ClassNotFoundException e) {
                logger.error("Failed to initialize field accessors", e);
                throw new RuntimeException("Cannot initialize filter chain accessors", e);
            }
        }

        public MonitoredFilterChain(FilterChain delegate) {
            this.delegate = delegate;
            try {
                if (delegate.getClass().getName().equals("org.apache.catalina.core.ApplicationFilterChain")) {
                    filterConfigs = (ApplicationFilterConfig[]) FILTERS_FIELD.get(delegate);
                } else {
                    logger.warn("Delegate is not ApplicationFilterChain, skipping filter extraction: {}", delegate.getClass());
                    filterConfigs = new ApplicationFilterConfig[0];
                }
            } catch (IllegalAccessException e) {
                logger.error("Failed to access filters field", e);
                filterConfigs = new ApplicationFilterConfig[0];
            }
        }

        @Override
        public void doFilter(ServletRequest request, ServletResponse response)
                throws IOException, ServletException {
            while (currentIndex < filterConfigs.length && filterConfigs[currentIndex] != null) {
                ApplicationFilterConfig filterConfig = filterConfigs[currentIndex];
                try {
                    Filter currentFilter = (Filter) FILTER_FIELD.get(filterConfig);
                    if (currentFilter instanceof FilterMonitor) {
                        currentIndex++; // Skip FilterMonitor to avoid recursion
                        continue;
                    } else if (currentFilter.getClass().getPackageName().startsWith("org.springframework")) {
                        System.out.println(currentFilter.getClass() + "is a spring filter, skip.");
                        currentIndex++; // Skip FilterMonitor to avoid recursion
                        continue;
                    } else if (currentFilter.getClass().getPackageName().startsWith("org.apache.tomcat")) {
                        System.out.println(currentFilter.getClass() + "is a spring filter, skip.");
                        currentIndex++; // Skip FilterMonitor to avoid recursion
                        continue;
                    }
                    String filterName = currentFilter != null ? currentFilter.getClass().getSimpleName() : "UnknownFilter";
                    logInputParameters(request, filterName);
                    long startTime = System.currentTimeMillis();
                    currentIndex++;
                    currentFilter.doFilter(request, response, this);
                    long duration = System.currentTimeMillis() - startTime;
                    filterTimings.put(filterName, duration);
                    logOutputParameters(response, filterName);
                    return; // Exit after processing one filter
                } catch (IllegalAccessException e) {
                    logger.error("Failed to access filter instance for {}", filterConfig.getFilterName(), e);
                    currentIndex++;
                }
            }
            delegate.doFilter(request, response); // No more filters, proceed to servlet
        }

        private void logInputParameters(ServletRequest request, String filterName) {
            if (request instanceof HttpServletRequest httpRequest) {
                StringBuilder params = new StringBuilder();
                params.append("Method=").append(httpRequest.getMethod()).append(", ");
                params.append("URI=").append(httpRequest.getRequestURI()).append(", ");
                params.append("QueryString=").append(httpRequest.getQueryString() != null ? httpRequest.getQueryString() : "none").append(", ");
                params.append("Headers={");
                Enumeration<String> headerNames = httpRequest.getHeaderNames();
                if (headerNames != null) {
                    Collections.list(headerNames).forEach(header ->
                            params.append(header).append("=").append(httpRequest.getHeader(header)).append(", "));
                }
                if (params.toString().endsWith(", ")) {
                    params.setLength(params.length() - 2);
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
                Collection<String> headerNames = httpResponse.getHeaderNames();
                if (headerNames != null) {
                    headerNames.forEach(header ->
                            params.append(header).append("=").append(httpResponse.getHeader(header)).append(", "));
                }
                if (params.toString().endsWith(", ")) {
                    params.setLength(params.length() - 2);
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