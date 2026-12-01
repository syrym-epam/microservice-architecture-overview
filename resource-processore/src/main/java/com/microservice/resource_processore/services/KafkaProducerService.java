package com.microservice.resource_processore.services;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import com.microservice.resource_processore.util.MessageTraceHelper;
import com.microservice.resource_processore.util.TraceContext;

@Service
public class KafkaProducerService {

    private static final Logger log = LoggerFactory.getLogger(KafkaProducerService.class);
    private static final String TOPIC = "SONG";

    private final KafkaTemplate<String, String> kafkaTemplate;

    public KafkaProducerService(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void sendMessage(String message) {
        String traceId = MessageTraceHelper.outboundTraceId();
        ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, message);
        record.headers().add(new RecordHeader(
                TraceContext.TRACE_ID_HEADER,
                traceId.getBytes(StandardCharsets.UTF_8)));

        kafkaTemplate.send(record);
        log.info("Published message '{}' to topic '{}' with {}= {}",
                message, TOPIC, TraceContext.TRACE_ID_HEADER, traceId);
    }
}