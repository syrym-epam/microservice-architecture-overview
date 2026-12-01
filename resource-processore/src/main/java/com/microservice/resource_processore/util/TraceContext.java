package com.microservice.resource_processore.util;

import java.util.UUID;

public final class TraceContext {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String MDC_TRACE_ID_KEY = "traceId";

    private static final ThreadLocal<String> CURRENT_TRACE_ID = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void setTraceId(String traceId) {
        CURRENT_TRACE_ID.set(traceId);
    }

    public static String getTraceId() {
        return CURRENT_TRACE_ID.get();
    }

    public static String getOrCreateTraceId() {
        String existing = CURRENT_TRACE_ID.get();
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        String generated = UUID.randomUUID().toString();
        CURRENT_TRACE_ID.set(generated);
        return generated;
    }

    public static void clear() {
        CURRENT_TRACE_ID.remove();
    }
}