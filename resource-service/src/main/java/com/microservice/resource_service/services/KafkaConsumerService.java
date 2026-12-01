package com.microservice.resource_service.services;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import com.microservice.resource_service.util.MessageTraceHelper;
import com.microservice.resource_service.util.TraceContext;

@Service
public class KafkaConsumerService {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerService.class);
    private static final String TOPIC = "SONG";
    private static final String TOPIC_GROUP_ID = "microservice";
    private static final String MDC_RESOURCE_ID_KEY = "resourceId";

    private final ServiceResource serviceResource;

    KafkaConsumerService(ServiceResource serviceResource) {
        this.serviceResource = serviceResource;
    }

    @KafkaListener(topics = TOPIC, groupId = TOPIC_GROUP_ID)
    public void consumeMessage(ConsumerRecord<String, String> record) {
        String message = record.value();
        String incomingTraceId = extractTraceIdHeader(record);

        MessageTraceHelper.runWithIncomingTraceId(incomingTraceId, () -> {
            log.info("Consumed Kafka message on topic '{}': payload={}", TOPIC, message);
            try {
                Long resourceId = Long.valueOf(message.trim());
                MDC.put(MDC_RESOURCE_ID_KEY, String.valueOf(resourceId));
                try {
                    serviceResource.updateResource(resourceId);
                    log.info("Completed updateResource for resourceId={}", resourceId);
                } finally {
                    MDC.remove(MDC_RESOURCE_ID_KEY);
                }
            } catch (NumberFormatException e) {
                log.error("Invalid non-numeric Kafka message payload on topic '{}': {}", TOPIC, message, e);
                throw new IllegalStateException(e);
            } catch (Exception e) {
                log.error("Failed processing Kafka message on topic '{}': {}", TOPIC, message, e);
                throw new IllegalStateException(e);
            }
            return null;
        });
    }

    private String extractTraceIdHeader(ConsumerRecord<String, String> record) {
        if (record == null || record.headers() == null) {
            return null;
        }
        Header header = record.headers().lastHeader(TraceContext.TRACE_ID_HEADER);
        if (header == null || header.value() == null) {
            return null;
        }
        return new String(header.value(), StandardCharsets.UTF_8).trim();
    }
}