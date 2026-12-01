package com.microservice.storage_service.services;

import java.util.Arrays;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.microservice.storage_service.dto.StorageRequestDTO;
import com.microservice.storage_service.entities.StorageEntity;
import com.microservice.storage_service.entities.StorageType;
import com.microservice.storage_service.repositories.StorageRepository;
import com.microservice.storage_service.util.MessageTraceHelper;

import jakarta.annotation.PostConstruct;
import jakarta.transaction.Transactional;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
public class StorageService {

    private static final Logger log = LoggerFactory.getLogger(StorageService.class);
    private static final String MDC_STORAGE_ID_KEY = "storageId";
    private static final String MDC_STORAGE_IDS_KEY = "storageIds";

    private final StorageRepository storageRepository;
    private final S3Client s3Client;

    @Value("${aws.region:us-east-1}")
    private String awsRegion;

    public StorageService(StorageRepository storageRepository, S3Client s3Client) {
        this.storageRepository = storageRepository;
        this.s3Client = s3Client;
    }

    @PostConstruct
    public void initDefaultStorages() {
        MessageTraceHelper.runWithIncomingTraceId(null, () -> {
            log.info("Initializing default storages in region='{}'", awsRegion);
            createDefaultStorageIfNotExists(StorageType.STAGING, "staging-mp3", "files/");
            createDefaultStorageIfNotExists(StorageType.PERMANENT, "permanent-mp3", "files/");
            log.info("Finished initializing default storages");
            return null;
        });
    }

    private void createDefaultStorageIfNotExists(StorageType type, String bucket, String path) {
        if (!storageRepository.existsByStorageType(type)) {
            log.info("Default storage for type={} not found; creating bucket='{}' and storage record at path='{}'",
                    type, bucket, path);
            ensureBucketExists(bucket);
            StorageEntity entity = new StorageEntity();
            entity.setStorageType(type);
            entity.setBucket(bucket);
            entity.setPath(path);
            StorageEntity saved = storageRepository.save(entity);

            String previousStorageId = MDC.get(MDC_STORAGE_ID_KEY);
            MDC.put(MDC_STORAGE_ID_KEY, String.valueOf(saved.getId()));
            try {
                log.info("Created default storage id={} for type={} with bucket='{}'",
                        saved.getId(), type, bucket);
            } finally {
                restoreMdcKey(MDC_STORAGE_ID_KEY, previousStorageId);
            }
        } else {
            log.debug("Default storage for type={} already exists; skipping creation", type);
        }
    }

    private void ensureBucketExists(String bucketName) {
        log.debug("Checking S3 bucket existence: bucket='{}'", bucketName);
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucketName).build());
            log.debug("S3 bucket already exists: bucket='{}'", bucketName);
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                log.info("S3 bucket='{}' not found (404); creating bucket", bucketName);
                s3Client.createBucket(CreateBucketRequest.builder().bucket(bucketName).build());
                log.info("Created S3 bucket='{}'", bucketName);
            } else {
                log.error("S3 error checking bucket='{}' (statusCode={})", bucketName, e.statusCode(), e);
                throw e;
            }
        }
    }

    @Transactional
    public Long createStorage(StorageRequestDTO dto) {
        log.info("Creating storage configuration: type={}, bucket='{}', path='{}'",
                dto.storageType(), dto.bucket(), dto.path());
        ensureBucketExists(dto.bucket());
        StorageEntity entity = new StorageEntity();
        entity.setStorageType(dto.storageType());
        entity.setBucket(dto.bucket());
        entity.setPath(dto.path());
        Long id = storageRepository.save(entity).getId();

        String previousStorageId = MDC.get(MDC_STORAGE_ID_KEY);
        MDC.put(MDC_STORAGE_ID_KEY, String.valueOf(id));
        try {
            log.info("Saved storage configuration id={} for type={} and bucket='{}'",
                    id, dto.storageType(), dto.bucket());
        } finally {
            restoreMdcKey(MDC_STORAGE_ID_KEY, previousStorageId);
        }
        return id;
    }

    public List<StorageEntity> getAllStorages() {
        List<StorageEntity> storages = storageRepository.findAll();
        log.debug("Fetched {} storage configurations", storages.size());
        return storages;
    }

    @Transactional
    public List<Long> deleteStorages(String data) {
        String previousStorageIds = MDC.get(MDC_STORAGE_IDS_KEY);
        if (data != null && !data.isBlank()) {
            MDC.put(MDC_STORAGE_IDS_KEY, data.trim());
        }

        try {
            log.info("Requested deletion of storage configurations for ids='{}'", data);
            List<Long> ids = Arrays.stream(data.split(",")).map(Long::valueOf).toList();
            List<StorageEntity> found = storageRepository.findAllById(ids);
            List<Long> existingIds = found.stream().map(StorageEntity::getId).toList();

            if (!existingIds.isEmpty()) {
                storageRepository.deleteAllByIdInBatch(existingIds);
                log.info("Deleted {} storage configurations: ids={}", existingIds.size(), existingIds);
            } else {
                log.warn("No matching storage configurations found to delete for ids={}", ids);
            }
            return existingIds;
        } finally {
            restoreMdcKey(MDC_STORAGE_IDS_KEY, previousStorageIds);
        }
    }

    private static void restoreMdcKey(String key, String previousValue) {
        if (previousValue != null) {
            MDC.put(key, previousValue);
        } else {
            MDC.remove(key);
        }
    }
}