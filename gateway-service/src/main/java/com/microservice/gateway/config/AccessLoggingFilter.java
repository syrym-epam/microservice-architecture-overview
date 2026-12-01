package com.microservice.gateway.config;

import java.net.URI;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

@Component
public class AccessLoggingFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessLoggingFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startTime = System.currentTimeMillis();
        String method = exchange.getRequest().getMethod() != null
                ? exchange.getRequest().getMethod().name()
                : "UNKNOWN";
        String path = exchange.getRequest().getURI().getRawPath();

        return Mono.deferContextual(ctx -> {
            String traceId = ctx.getOrDefault(TraceIdGatewayFilter.REACTOR_CONTEXT_KEY, "");

            return chain.filter(exchange).doFinally(signalType -> {
                String previousMdc = MDC.get(TraceIdGatewayFilter.MDC_TRACE_ID_KEY);
                if (!traceId.isBlank()) {
                    MDC.put(TraceIdGatewayFilter.MDC_TRACE_ID_KEY, traceId);
                }
                try {
                    Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
                    URI targetUri = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
                    Integer status = exchange.getResponse().getStatusCode() != null
                            ? exchange.getResponse().getStatusCode().value()
                            : null;
                    long durationMs = System.currentTimeMillis() - startTime;

                    log.info("gateway_request method={} path={} routeId={} targetUri={} status={} durationMs={}",
                            method,
                            path,
                            route != null ? route.getId() : "none",
                            targetUri,
                            status,
                            durationMs);
                } finally {
                    if (previousMdc != null) {
                        MDC.put(TraceIdGatewayFilter.MDC_TRACE_ID_KEY, previousMdc);
                    } else {
                        MDC.remove(TraceIdGatewayFilter.MDC_TRACE_ID_KEY);
                    }
                }
            });
        });
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 1;
    }
}