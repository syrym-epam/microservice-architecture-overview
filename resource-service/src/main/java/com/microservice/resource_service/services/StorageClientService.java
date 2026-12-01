package com.microservice.resource_service.services;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import com.microservice.resource_service.dto.StorageEntityDTO;
import com.microservice.resource_service.entities.StorageType;
import com.microservice.resource_service.exceptions.DataNotFoundException;
import com.microservice.resource_service.util.TraceIdHttpInterceptor;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

@Service
public class StorageClientService {

    private static final Logger log = LoggerFactory.getLogger(StorageClientService.class);

    private final RestTemplate restTemplate;
    private final DiscoveryClient discoveryClient;

    @Value("${storage-service.url:http://localhost:8087}")
    private String storageServiceUrl;

    public StorageClientService(
            DiscoveryClient discoveryClient,
            TraceIdHttpInterceptor traceIdHttpInterceptor) {
        this.restTemplate = new RestTemplate();
        this.restTemplate.setInterceptors(List.of(traceIdHttpInterceptor));
        this.discoveryClient = discoveryClient;
    }

    @CircuitBreaker(name = "storageService", fallbackMethod = "getDefaultStorageFallback")
    public StorageEntityDTO getStorageByType(StorageType type) {
        String url = discoveryClient.getInstances("STORAGE-SERVICE").getFirst().getUri() + "/storages";
        log.debug("Fetching storage configurations for type={} from {}", type, url);

        List<StorageEntityDTO> storages = restTemplate.exchange(
                url,
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<List<StorageEntityDTO>>() {}
        ).getBody();

        if (storages != null) {
            for (StorageEntityDTO storage : storages) {
                if (type == storage.getStorageType()) {
                    return storage;
                }
            }
        }

        throw new DataNotFoundException("Storage type " + type + " not found");
    }

    private StorageEntityDTO getDefaultStorageFallback(StorageType type, Throwable t) {
        log.warn("CircuitBreaker switched to getDefaultStorageFallback for storageType={}", type, t);
        if (StorageType.STAGING == type) {
            return new StorageEntityDTO(-1L, StorageType.STAGING, "staging-mp3", "files/");
        } else {
            return new StorageEntityDTO(-1L, StorageType.PERMANENT, "permanent-mp3", "files/");
        }
    }
}