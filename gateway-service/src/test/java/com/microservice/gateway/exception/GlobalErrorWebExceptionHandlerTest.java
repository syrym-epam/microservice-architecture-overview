package com.microservice.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;

import io.netty.handler.timeout.ReadTimeoutException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class GlobalErrorWebExceptionHandlerTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final GlobalErrorWebExceptionHandler handler = new GlobalErrorWebExceptionHandler(objectMapper);

    private MockServerWebExchange exchange() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/songs/1"));
        Route route = Route.async()
                .id("song-route")
                .uri(URI.create("lb://SONG-SERVICE"))
                .predicate(e -> true)
                .build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        return exchange;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> body(MockServerWebExchange exchange) throws Exception {
        return objectMapper.readValue(exchange.getResponse().getBodyAsString().block(), Map.class);
    }

    @Test
    void noInstanceAvailable_returns503WithStandardMessage() throws Exception {
        MockServerWebExchange exchange = exchange();

        handler.handle(exchange, new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Unable to find instance for SONG-SERVICE")).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(body(exchange)).containsEntry("errorCode", "503")
                .containsEntry("errorMessage", "Service 'SONG-SERVICE' is currently unavailable. Please try again later.");
    }

    @Test
    void connectionRefused_returns503WithStandardMessage() throws Exception {
        MockServerWebExchange exchange = exchange();

        handler.handle(exchange, new RuntimeException("wrapper", new ConnectException("Connection refused"))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(body(exchange)).containsEntry("errorCode", "503")
                .containsEntry("errorMessage", "Service 'SONG-SERVICE' is currently unavailable. Please try again later.");
    }

    @Test
    void readTimeout_returns504WithStandardMessage() throws Exception {
        MockServerWebExchange exchange = exchange();

        handler.handle(exchange, ReadTimeoutException.INSTANCE).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(body(exchange)).containsEntry("errorCode", "504")
                .containsEntry("errorMessage", "Service 'SONG-SERVICE' did not respond in time. Please try again later.");
    }

    @Test
    void unknownRoute_returns404() throws Exception {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/unknown"));

        handler.handle(exchange, new ResponseStatusException(HttpStatus.NOT_FOUND)).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body(exchange)).containsEntry("errorCode", "404")
                .containsEntry("errorMessage", "The requested route or resource could not be found.");
    }

    @Test
    void unexpectedException_returns500WithoutLeakingDetails() throws Exception {
        MockServerWebExchange exchange = exchange();

        handler.handle(exchange, new IllegalStateException("secret internal detail")).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(body(exchange)).containsEntry("errorCode", "500")
                .containsEntry("errorMessage", "An unexpected error occurred. Please try again later.");
    }
}
