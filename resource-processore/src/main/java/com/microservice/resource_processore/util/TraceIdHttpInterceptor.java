package com.microservice.resource_processore.util;

import java.io.IOException;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

@Component
public class TraceIdHttpInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request,
            byte[] body,
            ClientHttpRequestExecution execution) throws IOException {

        String traceId = TraceContext.getOrCreateTraceId();
        if (!request.getHeaders().containsHeader(TraceContext.TRACE_ID_HEADER)) {
            request.getHeaders().add(TraceContext.TRACE_ID_HEADER, traceId);
        }
        return execution.execute(request, body);
    }
}