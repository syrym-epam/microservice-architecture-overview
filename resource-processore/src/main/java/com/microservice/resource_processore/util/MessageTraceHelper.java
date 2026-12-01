package com.microservice.resource_processore.util;

import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.MDC;

public final class MessageTraceHelper {

    private MessageTraceHelper() {
    }

    /** Call when building/publishing a message to inject the current trace ID. */
    public static String outboundTraceId() {
        return TraceContext.getOrCreateTraceId();
    }

    /** Call when consuming a message so logs and downstream calls share the producer's trace ID. */
    public static <T> T runWithIncomingTraceId(String incomingTraceId, Supplier<T> action) {
        String previousTrace = TraceContext.getTraceId();
        String previousMdc = MDC.get(TraceContext.MDC_TRACE_ID_KEY);

        String effectiveTraceId = (incomingTraceId != null && !incomingTraceId.isBlank())
                ? incomingTraceId.trim()
                : UUID.randomUUID().toString();

        TraceContext.setTraceId(effectiveTraceId);
        MDC.put(TraceContext.MDC_TRACE_ID_KEY, effectiveTraceId);
        try {
            return action.get();
        } finally {
            if (previousTrace != null) {
                TraceContext.setTraceId(previousTrace);
            } else {
                TraceContext.clear();
            }
            if (previousMdc != null) {
                MDC.put(TraceContext.MDC_TRACE_ID_KEY, previousMdc);
            } else {
                MDC.remove(TraceContext.MDC_TRACE_ID_KEY);
            }
        }
    }
}