package com.microservice.resource_processore.services;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.mp3.Mp3Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.microservice.resource_processore.dto.EntitySongDTO;
import com.microservice.resource_processore.exceptions.MetaDataFieldResourceNotFoundException;
import com.microservice.resource_processore.exceptions.RestTemplateErrorException;
import com.microservice.resource_processore.util.MessageTraceHelper;
import com.microservice.resource_processore.util.TraceContext;

@Service
public class ServiceResourceProcessor {

    private static final Logger log = LoggerFactory.getLogger(ServiceResourceProcessor.class);
    private static final String MDC_RESOURCE_ID_KEY = "resourceId";
    private static final String RESOURCE_SERVICE_ID = "RESOURCE-SERVICE";
    private static final String SONG_SERVICE_ID = "SONG-SERVICE";

    private final RestTemplate restTemplate;
    private final DiscoveryClient discoveryClient;
    private final KafkaProducerService kafkaProducerService;
    private final String resourceServiceUrl;
    private final String songServiceUrl;

    ServiceResourceProcessor(
            DiscoveryClient discoveryClient,
            KafkaProducerService kafkaProducerService,
            @Qualifier("oauthRestTemplate") RestTemplate oauthRestTemplate,
            @Value("${resource-service.url:http://localhost:8081}") String resourceServiceUrl,
            @Value("${song-service.url:http://localhost:8082}") String songServiceUrl) {
        this.restTemplate = oauthRestTemplate;
        this.discoveryClient = discoveryClient;
        this.kafkaProducerService = kafkaProducerService;
        this.resourceServiceUrl = resourceServiceUrl;
        this.songServiceUrl = songServiceUrl;
    }

    @KafkaListener(topics = "mp3", groupId = "microservice")
    public void consumeMessage(ConsumerRecord<String, String> record) {
        String message = record.value();
        String incomingTraceId = extractTraceIdHeader(record);

        MessageTraceHelper.runWithIncomingTraceId(incomingTraceId, () -> {
            log.info("Consumed Kafka message on topic 'mp3': payload={}", message);
            try {
                Long resourceId = Long.valueOf(message);
                MDC.put(MDC_RESOURCE_ID_KEY, String.valueOf(resourceId));
                try {
                    pullMP3FileByIdFromResourceService(resourceId);
                    kafkaProducerService.sendMessage(message);
                    log.info("Successfully processed and forwarded resourceId={}", resourceId);
                } finally {
                    MDC.remove(MDC_RESOURCE_ID_KEY);
                }
            } catch (NumberFormatException e) {
                log.error("Invalid non-numeric Kafka message payload: {}", message, e);
                throw new IllegalStateException(e);
            } catch (Exception e) {
                log.error("Failed processing Kafka message: {}", message, e);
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

    public Metadata makeMetadataFromClass(Object obj) {
        Metadata metadata = new Metadata();

        Field[] attributes = obj.getClass().getDeclaredFields();
        for (int i = 1; i < attributes.length; i++) {
            try {
                metadata.set(attributes[i].getName(), "" + Optional.ofNullable(attributes[i].get(obj)).orElse(""));
            } catch (IllegalArgumentException | IllegalAccessException e) {
                log.warn("Skipped field '{}' while building metadata from {}", attributes[i].getName(), obj.getClass().getSimpleName(), e);
            }
        }

        return metadata;
    }

    public Optional<String> calcDurationMP3(String value) {
        if (value == null) {
            return Optional.empty();
        }
        double second = Double.parseDouble(value);
        int totalSecs = (int) Math.round(second);
        int mins = totalSecs / 60;
        int secs = totalSecs % 60;
        return Optional.of("%02d:%02d".formatted(mins, secs));
    }

    public Metadata extractMetadataFromMP3File(byte[] data) {
        Metadata metaData = new Metadata();
        try {
            BodyContentHandler handler = new BodyContentHandler();
            ParseContext context = new ParseContext();
            Mp3Parser parser = new Mp3Parser();
            parser.parse(new ByteArrayInputStream(data), handler, metaData, context);
            log.debug("Parsed MP3 metadata fields count={}", metaData.names().length);
        } catch (Exception e) {
            log.warn("Failed to parse MP3 bytes with Tika; returning partial/empty metadata", e);
            return metaData;
        }

        return metaData;
    }

    public EntitySongDTO applyMetadatatoEntity(byte[] data) {
        Metadata metadata = extractMetadataFromMP3File(data);

        var entitySongDTO = new EntitySongDTO();
        entitySongDTO.setName(
                Optional.ofNullable(metadata.get("dc:title"))
                        .filter(Predicate.not(String::isBlank))
                        .orElseThrow(() -> {
                            log.error("Missing required MP3 metadata field: title (dc:title)");
                            return new MetaDataFieldResourceNotFoundException("title");
                        }));
        entitySongDTO.setArtist(
                Optional.ofNullable(metadata.get("xmpDM:artist"))
                        .or(() -> Optional.ofNullable(metadata.get("author")))
                        .filter(Predicate.not(String::isBlank))
                        .orElseThrow(() -> {
                            log.error("Missing required MP3 metadata field: artist");
                            return new MetaDataFieldResourceNotFoundException("artist");
                        }));
        entitySongDTO.setAlbum(
                Optional.ofNullable(metadata.get("xmpDM:album"))
                        .filter(Predicate.not(String::isBlank))
                        .orElseThrow(() -> {
                            log.error("Missing required MP3 metadata field: album (xmpDM:album)");
                            return new MetaDataFieldResourceNotFoundException("album");
                        }));
        entitySongDTO.setYear(
                Optional.ofNullable(metadata.get("xmpDM:releaseDate"))
                        .or(() -> Optional.ofNullable(metadata.get("xmpDM:Year recorded")))
                        .or(() -> Optional.ofNullable(metadata.get("xmpDM:year")))
                        .filter(Predicate.not(String::isBlank))
                        .orElseThrow(() -> {
                            log.error("Missing required MP3 metadata field: year");
                            return new MetaDataFieldResourceNotFoundException("year");
                        }));
        entitySongDTO.setDuration(calcDurationMP3(metadata.get("xmpDM:duration"))
                .orElseThrow(() -> {
                    log.error("Missing required MP3 metadata field: duration (xmpDM:duration)");
                    return new MetaDataFieldResourceNotFoundException("duration");
                }));

        log.info("Extracted song metadata: title='{}', artist='{}', album='{}', year='{}', duration='{}'",
                entitySongDTO.getName(), entitySongDTO.getArtist(), entitySongDTO.getAlbum(),
                entitySongDTO.getYear(), entitySongDTO.getDuration());
        return entitySongDTO;
    }

    public void extractAndSaveFromMP3FileMetedataToSongService(byte[] data, Long ID) {
        EntitySongDTO entitySongDTO = applyMetadatatoEntity(data);
        entitySongDTO.setId(ID);

        String baseUri = resolveServiceBaseUri(SONG_SERVICE_ID, songServiceUrl);
        String targetUrl = UriComponentsBuilder.fromUriString(baseUri)
                .path("/songs")
                .toUriString();

        log.info("Posting song metadata for id={} to {}", ID, targetUrl);
        try {
            restTemplate.postForObject(targetUrl, entitySongDTO, EntitySongDTO.class);
            log.info("Saved song metadata for id={} in SONG-SERVICE", ID);
        } catch (Exception e) {
            log.error("Error saving song metadata for id={} to {}", ID, targetUrl, e);
            throw new RestTemplateErrorException(e.getMessage());
        }
    }

    public void pullMP3FileByIdFromResourceService(Long ID) {
        String baseUri = resolveServiceBaseUri(RESOURCE_SERVICE_ID, resourceServiceUrl);
        String resourceUrl = UriComponentsBuilder.fromUriString(baseUri)
                .path("/resources/{id}")
                .buildAndExpand(ID)
                .toUriString();

        log.info("Fetching MP3 resource id={} from {}", ID, resourceUrl);
        try {
            byte[] file = restTemplate.getForObject(resourceUrl, byte[].class);
            int size = (file != null) ? file.length : 0;
            log.debug("Fetched {} bytes for resource id={}", size, ID);
            extractAndSaveFromMP3FileMetedataToSongService(file, ID);
        } catch (Exception e) {
            log.error("Error fetching MP3 resource id={} from {}", ID, resourceUrl, e);
            throw new RestTemplateErrorException(e.getMessage());
        }
    }

    private String resolveServiceBaseUri(String serviceId, String fallbackUrl) {
        List<ServiceInstance> instances = discoveryClient.getInstances(serviceId);
        if (instances != null && !instances.isEmpty()) {
            URI uri = instances.get(0).getUri();
            if (uri != null) {
                return trimTrailingSlash(uri.toString());
            }
        }

        if (StringUtils.hasText(fallbackUrl)) {
            log.warn("No instances found for serviceId={}; falling back to configured url={}", serviceId, fallbackUrl);
            return trimTrailingSlash(fallbackUrl);
        }

        throw new IllegalStateException("No available instances or fallback URL for service " + serviceId);
    }

    private String trimTrailingSlash(String uri) {
        return uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
    }
}