package com.microservice.resource_service.services;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.client.RestTemplate;

import com.microservice.resource_service.dto.StorageEntityDTO;
import com.microservice.resource_service.entities.EntityResource;
import com.microservice.resource_service.entities.StorageType;
import com.microservice.resource_service.exceptions.ContentTypeException;
import com.microservice.resource_service.exceptions.DataNotFoundException;
import com.microservice.resource_service.exceptions.DataReadErrorException;
import com.microservice.resource_service.exceptions.RestTemplateErrorException;
import com.microservice.resource_service.exceptions.S3AWSExceptions;
import com.microservice.resource_service.repositories.RepositoryResource;
import com.microservice.resource_service.util.TraceIdHttpInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.transaction.Transactional;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
public class ServiceResource {

    private static final Logger log = LoggerFactory.getLogger(ServiceResource.class);
    private static final String MEDIA_TYPE_MP3 = "audio/mpeg";
    private static final String MDC_RESOURCE_ID = "resourceId";
    private static final String MDC_RESOURCE_IDS = "resourceIds";

    private final S3Client s3Client;
    private final RepositoryResource repositoryResource;
    private final RestTemplate restTemplate;
    private final DiscoveryClient discoveryClient;
    private final KafkaProducerService kafkaProducerService;
    private final StorageClientService storageClientService;


    public ServiceResource(RepositoryResource repositoryResource,
        DiscoveryClient discoveryClient,
        S3Client s3Client,
        KafkaProducerService kafkaProducerService,
        StorageClientService storageClientService,
        TraceIdHttpInterceptor traceIdHttpInterceptor) {
        this.repositoryResource = repositoryResource;
        this.restTemplate = new RestTemplate();
        this.restTemplate.setInterceptors(List.of(traceIdHttpInterceptor));
        this.discoveryClient = discoveryClient;
        this.s3Client = s3Client;
        this.kafkaProducerService = kafkaProducerService;
        this.storageClientService = storageClientService;
    }
    

    public Long preSaveResource(byte[] data, HttpServletRequest request) throws IOException {
        String rawContentType = request.getContentType();
        log.debug("Validating incoming resource upload with Content-Type='{}', size={} bytes",
                rawContentType, data != null ? data.length : 0);

        MimeType mimeType = MimeTypeUtils.parseMimeType(rawContentType);
        String contentType = "%s/%s".formatted(mimeType.getType(), mimeType.getSubtype());

        if (!contentType.equalsIgnoreCase(MEDIA_TYPE_MP3)) {
            log.warn("Rejected upload due to unsupported Content-Type='{}' (expected '{}')",
                    contentType, MEDIA_TYPE_MP3);
            throw new ContentTypeException("Invalid file format: %s. Only MP3 files are allowed".formatted(contentType));
        }

        try {
            Long resourceId = saveResource(data);
            MDC.put(MDC_RESOURCE_ID, String.valueOf(resourceId));
            try {
                log.info("Pre-save completed for resource id={}", resourceId);
                return resourceId;
            } finally {
                MDC.remove(MDC_RESOURCE_ID);
            }
        } catch (IOException e) {
            log.error("IOException during saveResource in preSaveResource", e);
            throw new IOException("An error occurred on the server");
        }
    }

    @Transactional
    public Long saveResource(byte[] data) throws IOException {
        String fileName = UUID.randomUUID().toString();
        StorageEntityDTO storageEntity = storageClientService.getStorageByType(StorageType.STAGING);
        String path = storageEntity.getPath() + fileName;

        log.info("Uploading MP3 resource fileName='{}' to S3 bucket='{}', path='{}', storageType={}, size={} bytes",
                fileName, storageEntity.getBucket(), path, StorageType.STAGING, data.length);

        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(storageEntity.getBucket())
                .key(path)
                .contentType(MEDIA_TYPE_MP3)
                .contentLength((long) data.length)
                .build();

        s3Client.putObject(putObjectRequest, RequestBody.fromBytes(data));
        log.debug("Uploaded MP3 object fileName='{}' to S3 path='{}'", fileName, path);

        EntityResource entityResource = new EntityResource();
        entityResource.setFileName(fileName);
        entityResource.setPath(path);
        entityResource.setStorageType(StorageType.STAGING);
        entityResource = repositoryResource.save(entityResource);

        MDC.put(MDC_RESOURCE_ID, String.valueOf(entityResource.getId()));
        try {
            log.info("Saved EntityResource id={}, fileName='{}', path='{}', storageType={}",
                    entityResource.getId(), entityResource.getFileName(), entityResource.getPath(), entityResource.getStorageType());

            kafkaProducerService.sendMessage(entityResource.getId().toString());
            log.info("Published EntityResource id={}, fileName='{}' to Kafka",
                    entityResource.getId(), entityResource.getFileName());

            return entityResource.getId();
        } finally {
            MDC.remove(MDC_RESOURCE_ID);
        }
    }

    public byte[] getResource(Long id) {
        MDC.put(MDC_RESOURCE_ID, String.valueOf(id));
        try {
            log.debug("Fetching EntityResource id={}", id);
            if (!existResource(id)) {
                log.warn("EntityResource id={} does not exist", id);
                throw new DataNotFoundException("Resource with ID=%d not found".formatted(id));
            }

            EntityResource entityResource = repositoryResource
                    .findById(id)
                    .orElseThrow(() -> {
                        log.warn("EntityResource id={} not found in database during lookup", id);
                        return new DataNotFoundException("Audio file with %d not found in Database".formatted(id));
                    });

            StorageEntityDTO storageEntity = storageClientService.getStorageByType(entityResource.getStorageType());

            GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                    .bucket(storageEntity.getBucket())
                    .key(entityResource.getPath())
                    .build();

            try (ResponseInputStream<GetObjectResponse> s3Stream = s3Client.getObject(getObjectRequest)) {
                byte[] bytes = s3Stream.readAllBytes();
                log.info("Retrieved EntityResource id={}, fileName='{}', path='{}', storageType={} ({} bytes) from bucket='{}'",
                        id, entityResource.getFileName(), entityResource.getPath(), entityResource.getStorageType(),
                        bytes.length, storageEntity.getBucket());
                return bytes;
            } catch (IOException e) {
                log.error("Failed to read bytes from S3 for EntityResource id={}, fileName='{}', path='{}', storageType={}",
                        id, entityResource.getFileName(), entityResource.getPath(), entityResource.getStorageType(), e);
                throw new DataReadErrorException(
                        "Failed to read file bytes from S3: %s".formatted(entityResource.getFileName()));
            }
        } finally {
            MDC.remove(MDC_RESOURCE_ID);
        }
    }

    public void updateResource(Long ID) {
        MDC.put(MDC_RESOURCE_ID, String.valueOf(ID));
        try {
            EntityResource entityResource = repositoryResource
                    .findById(ID)
                    .orElseThrow(() -> {
                        log.warn("Cannot update EntityResource id={}; not found in database", ID);
                        return new DataNotFoundException("Audio file with %d not found in Database".formatted(ID));
                    });

            log.info("Promoting EntityResource id={}, fileName='{}' from storageType={} (path='{}') to {}",
                    ID, entityResource.getFileName(), entityResource.getStorageType(), entityResource.getPath(), StorageType.PERMANENT);

            StorageType previousType = entityResource.getStorageType();
            String previousPath = entityResource.getPath();

            StorageEntityDTO storageEntity = storageClientService.getStorageByType(StorageType.PERMANENT);
            String path = storageEntity.getPath() + entityResource.getFileName();

            var data = getResource(ID);
            MDC.put(MDC_RESOURCE_ID, String.valueOf(ID)); // Re-bind after nested getResource removes it

            PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                    .bucket(storageEntity.getBucket())
                    .key(path)
                    .contentType(MEDIA_TYPE_MP3)
                    .contentLength((long) data.length)
                    .build();

            s3Client.putObject(putObjectRequest, RequestBody.fromBytes(data));
            log.debug("Copied EntityResource id={}, fileName='{}' to S3 bucket='{}', path='{}', storageType={}",
                    ID, entityResource.getFileName(), storageEntity.getBucket(), path, StorageType.PERMANENT);

            deleteResourceFromS3(previousType, previousPath);

            entityResource.setPath(path);
            entityResource.setStorageType(StorageType.PERMANENT);
            repositoryResource.save(entityResource);
            log.info("Updated EntityResource id={}, fileName='{}' to storageType={}, path='{}'",
                    ID, entityResource.getFileName(), entityResource.getStorageType(), entityResource.getPath());
        } finally {
            MDC.remove(MDC_RESOURCE_ID);
        }
    }

    public void deleteResourceFromS3(StorageType type, String path) {
        StorageEntityDTO storageEntity = storageClientService.getStorageByType(type);
        log.info("Deleting S3 object bucket='{}', path='{}', storageType={}",
                storageEntity.getBucket(), path, type);

        DeleteObjectRequest request = DeleteObjectRequest.builder()
                .bucket(storageEntity.getBucket())
                .key(path)
                .build();
        try {
            s3Client.deleteObject(request);
            log.debug("Deleted S3 object bucket='{}', path='{}', storageType={}",
                    storageEntity.getBucket(), path, type);
        } catch (S3Exception e) {
            log.error("S3 error deleting object bucket='{}', path='{}', storageType={}",
                    storageEntity.getBucket(), path, type, e);
            throw new S3AWSExceptions(e.getMessage());
        }
    }

    public void deleteAllRecordsBucketByIDs(List<EntityResource> entityResources) {
        for (StorageType type : StorageType.values()) {
            List<ObjectIdentifier> fileNames = entityResources.stream()
                    .filter(entity -> entity.getStorageType() == type)
                    .map(entity -> ObjectIdentifier
                            .builder()
                            .key(entity.getPath())
                            .build())
                    .toList();

            if (fileNames.isEmpty()) {
                continue;
            }

            Delete delete = Delete.builder()
                    .objects(fileNames)
                    .quiet(false)
                    .build();

            StorageEntityDTO storageEntity = storageClientService.getStorageByType(type);
            log.info("Batch-deleting {} S3 objects from bucket='{}' for storageType={}",
                    fileNames.size(), storageEntity.getBucket(), type);

            DeleteObjectsRequest request = DeleteObjectsRequest.builder()
                    .bucket(storageEntity.getBucket())
                    .delete(delete)
                    .build();

            try {
                s3Client.deleteObjects(request);
                log.debug("Batch-deleted {} objects from bucket='{}' for storageType={}",
                        fileNames.size(), storageEntity.getBucket(), type);
            } catch (S3Exception e) {
                log.error("S3 error batch-deleting objects from bucket='{}' for storageType={}",
                        storageEntity.getBucket(), type, e);
                throw new S3AWSExceptions(e.getMessage());
            }
        }
    }

    @Transactional
    public List<Long> deleteAllResourceByIDs(String data) {
        MDC.put(MDC_RESOURCE_IDS, data);
        try {
            log.info("Requested bulk delete of EntityResource records for ids='{}'", data);
            List<Long> Ids = Arrays.stream(data.split(",")).map(Long::valueOf).toList();

            List<EntityResource> entityResources = repositoryResource.findAllById(Ids);
            List<Long> existingIds = entityResources.stream().map(EntityResource::getId).toList();
            log.info("Found {} existing EntityResource records to delete out of {} requested ids",
                    existingIds.size(), Ids.size());

            if (!existingIds.isEmpty()) {
                deleteAllRecordsBucketByIDs(entityResources);

                String result = existingIds.stream().map(String::valueOf).collect(Collectors.joining(","));
                MDC.put(MDC_RESOURCE_IDS, result);
                String songServiceUrl = discoveryClient.getInstances("SONG-SERVICE").getFirst().getUri() + "/songs?id=" + result;
                log.info("Calling SONG-SERVICE delete endpoint: {}", songServiceUrl);
                try {
                    restTemplate.delete(songServiceUrl);
                    log.debug("Deleted song metadata in SONG-SERVICE for resourceIds={}", result);
                } catch (Exception e) {
                    log.error("Failed calling SONG-SERVICE delete for resourceIds={} at {}", result, songServiceUrl, e);
                    throw new RestTemplateErrorException(e.getMessage());
                }

                repositoryResource.deleteAllByIdInBatch(existingIds);
                log.info("Deleted {} EntityResource records from database: resourceIds={}", existingIds.size(), existingIds);
            }

            return existingIds;
        } finally {
            MDC.remove(MDC_RESOURCE_IDS);
        }
    }

    public Boolean existResource(Long id) {
        boolean exists = repositoryResource.existsById(id);
        log.debug("Checked existence for EntityResource id={}: {}", id, exists);
        return exists;
    }
}