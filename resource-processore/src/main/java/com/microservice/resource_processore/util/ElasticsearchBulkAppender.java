package com.microservice.resource_processore.util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import net.logstash.logback.encoder.LogstashEncoder;

public class ElasticsearchBulkAppender extends AppenderBase<ILoggingEvent> {

    private final BlockingQueue<String> buffer = new LinkedBlockingQueue<>(4096);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private LogstashEncoder encoder;
    private ScheduledExecutorService scheduler;

    private String elasticsearchUrl = "http://localhost:9200";
    private String indexPrefix = "resource-processore-logs";
    private String serviceName = "resource-processore";
    private int batchSize = 20;
    private long flushIntervalMs = 1000L;
    private final List<String> mdcKeys = new ArrayList<>();

    public void setElasticsearchUrl(String elasticsearchUrl) {
        this.elasticsearchUrl = elasticsearchUrl;
    }

    public void setIndexPrefix(String indexPrefix) {
        this.indexPrefix = indexPrefix;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(1, batchSize);
    }

    public void setFlushIntervalMs(long flushIntervalMs) {
        this.flushIntervalMs = Math.max(100L, flushIntervalMs);
    }

    public void addIncludeMdcKeyName(String key) {
        if (key != null && !key.isBlank()) {
            this.mdcKeys.add(key);
        }
    }

    @Override
    public void start() {
        this.encoder = new LogstashEncoder();
        this.encoder.setContext(getContext());
        this.encoder.setCustomFields("{\"service\":\"" + escapeJson(serviceName) + "\"}");
        for (String key : mdcKeys) {
            this.encoder.addIncludeMdcKeyName(key);
        }
        this.encoder.start();

        super.start();

        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "es-log-flusher");
            t.setDaemon(true);
            return t;
        });
        this.scheduler.scheduleAtFixedRate(this::flushBatch, flushIntervalMs, flushIntervalMs, TimeUnit.MILLISECONDS);
    }

    @Override
    protected void append(ILoggingEvent eventObject) {
        if (!isStarted() || eventObject == null) {
            return;
        }
        byte[] encoded = encoder.encode(eventObject);
        if (encoded == null || encoded.length == 0) {
            return;
        }
        String jsonLine = new String(encoded, StandardCharsets.UTF_8).trim();
        if (!jsonLine.isEmpty()) {
            buffer.offer(jsonLine);
            if (buffer.size() >= batchSize) {
                scheduler.execute(this::flushBatch);
            }
        }
    }

    private synchronized void flushBatch() {
        if (buffer.isEmpty()) {
            return;
        }

        List<String> docs = new ArrayList<>(batchSize);
        buffer.drainTo(docs, batchSize);
        if (docs.isEmpty()) {
            return;
        }

        String indexName = indexPrefix + "-" + LocalDate.now(ZoneOffset.UTC);
        StringBuilder bulkPayload = new StringBuilder();
        for (String doc : docs) {
            bulkPayload.append("{\"index\":{\"_index\":\"").append(indexName).append("\"}}\n");
            bulkPayload.append(doc).append("\n");
        }

        String baseUrl = elasticsearchUrl.endsWith("/")
                ? elasticsearchUrl.substring(0, elasticsearchUrl.length() - 1)
                : elasticsearchUrl;

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/_bulk"))
                    .header("Content-Type", "application/x-ndjson")
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofString(bulkPayload.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                addWarn("Elasticsearch bulk index failed with HTTP " + response.statusCode() + ": " + response.body());
            }
        } catch (Exception ex) {
            // Avoid infinite log loops by reporting via Logback internal status rather than SLF4J
            addWarn("Failed to ship logs to Elasticsearch at " + baseUrl, ex);
        }
    }

    @Override
    public void stop() {
        if (!isStarted()) {
            return;
        }
        super.stop();
        if (scheduler != null) {
            scheduler.shutdown();
            try {
                flushBatch();
                if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                    scheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                scheduler.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        if (encoder != null) {
            encoder.stop();
        }
    }

    private static String escapeJson(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}