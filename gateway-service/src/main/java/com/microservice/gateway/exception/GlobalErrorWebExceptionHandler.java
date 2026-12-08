package com.microservice.gateway.exception;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.nio.channels.ClosedChannelException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import com.microservice.gateway.dto.ErrorResponseDTO;

import io.netty.handler.timeout.TimeoutException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import tools.jackson.databind.ObjectMapper;

@Component
@Order(-2)
public class GlobalErrorWebExceptionHandler implements ErrorWebExceptionHandler {

    static final String SERVICE_UNAVAILABLE_MESSAGE =
            "Service '%s' is currently unavailable. Please try again later.";
    static final String GATEWAY_TIMEOUT_MESSAGE =
            "Service '%s' did not respond in time. Please try again later.";
    static final String ROUTE_NOT_FOUND_MESSAGE = "The requested route or resource could not be found.";
    static final String UNEXPECTED_ERROR_MESSAGE = "An unexpected error occurred. Please try again later.";

    private static final Logger log = LoggerFactory.getLogger(GlobalErrorWebExceptionHandler.class);

    private final ObjectMapper objectMapper;

    public GlobalErrorWebExceptionHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();

        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        String service = resolveServiceName(exchange);
        HttpStatusCode status;
        String message;

        if (ex instanceof ResponseStatusException statusException) {
            status = statusException.getStatusCode();
            message = messageFor(status, service, statusException.getReason());
        } else if (isCausedBy(ex, TimeoutException.class, java.util.concurrent.TimeoutException.class)) {
            status = HttpStatus.GATEWAY_TIMEOUT;
            message = GATEWAY_TIMEOUT_MESSAGE.formatted(service);
        } else if (isCausedBy(ex, ConnectException.class, UnknownHostException.class, NoRouteToHostException.class,
                ClosedChannelException.class, PrematureCloseException.class)) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
            message = SERVICE_UNAVAILABLE_MESSAGE.formatted(service);
        } else {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
            message = UNEXPECTED_ERROR_MESSAGE;
        }

        if (status.is5xxServerError()) {
            log.error("gateway_error method={} path={} service={} status={} cause={}",
                    exchange.getRequest().getMethod(), exchange.getRequest().getPath().value(), service,
                    status.value(), ex.toString());
        } else {
            log.warn("gateway_error method={} path={} status={} cause={}",
                    exchange.getRequest().getMethod(), exchange.getRequest().getPath().value(),
                    status.value(), ex.toString());
        }

        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponseDTO body = new ErrorResponseDTO(String.valueOf(status.value()), message);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (RuntimeException e) {
            bytes = "{\"errorCode\":\"%d\",\"errorMessage\":\"%s\"}"
                    .formatted(status.value(), UNEXPECTED_ERROR_MESSAGE).getBytes();
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    private static String messageFor(HttpStatusCode status, String service, String reason) {
        if (status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()
                || status.value() == HttpStatus.BAD_GATEWAY.value()) {
            return SERVICE_UNAVAILABLE_MESSAGE.formatted(service);
        }
        if (status.value() == HttpStatus.GATEWAY_TIMEOUT.value()) {
            return GATEWAY_TIMEOUT_MESSAGE.formatted(service);
        }
        if (status.value() == HttpStatus.NOT_FOUND.value()) {
            return ROUTE_NOT_FOUND_MESSAGE;
        }
        if (status.is5xxServerError()) {
            return UNEXPECTED_ERROR_MESSAGE;
        }
        return reason != null ? reason : status.toString();
    }

    private static String resolveServiceName(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null || route.getUri() == null || route.getUri().getHost() == null) {
            return "requested";
        }
        return route.getUri().getHost();
    }

    @SafeVarargs
    private static boolean isCausedBy(Throwable ex, Class<? extends Throwable>... types) {
        for (Throwable current = ex; current != null; current = current.getCause()) {
            for (Class<? extends Throwable> type : types) {
                if (type.isInstance(current)) {
                    return true;
                }
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }
}
