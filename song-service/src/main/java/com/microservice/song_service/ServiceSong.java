package com.microservice.song_service;

import java.util.Arrays;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import com.microservice.song_service.dto.EntitySongDTO;
import com.microservice.song_service.entities.EntitySong;
import com.microservice.song_service.exceptions.DataNotFoundException;
import com.microservice.song_service.exceptions.MetaDataExistExceptions;
import com.microservice.song_service.repositories.RepositorySong;

import jakarta.transaction.Transactional;

@Service
public class ServiceSong {

    private static final Logger log = LoggerFactory.getLogger(ServiceSong.class);
    private static final String MDC_SONG_ID_KEY = "songId";
    private static final String MDC_SONG_IDS_KEY = "songIds";

    private final RepositorySong repositorySong;

    public ServiceSong(RepositorySong repositorySong) {
        this.repositorySong = repositorySong;
    }

    public Long saveSong(EntitySongDTO entityDto) {
        String previousSongId = MDC.get(MDC_SONG_ID_KEY);
        if (entityDto.getId() != null) {
            MDC.put(MDC_SONG_ID_KEY, String.valueOf(entityDto.getId()));
        }

        try {
            log.info("Saving song metadata for resource id={}, name='{}', artist='{}'",
                    entityDto.getId(), entityDto.getName(), entityDto.getArtist());

            if (repositorySong.existsById(entityDto.getId())) {
                log.warn("Duplicate song metadata rejected for id={}", entityDto.getId());
                throw new MetaDataExistExceptions("Metadata for resource ID=%d already exists".formatted(entityDto.getId()));
            }

            EntitySong entitySong = new EntitySong();
            entitySong.setId(entityDto.getId());
            entitySong.setAlbum(entityDto.getAlbum());
            entitySong.setArtist(entityDto.getArtist());
            entitySong.setName(entityDto.getName());
            entitySong.setDuration(entityDto.getDuration());
            entitySong.setYear(entityDto.getYear());

            repositorySong.save(entitySong);
            log.info("Saved song metadata for resource id={}", entitySong.getId());

            return entityDto.getId();
        } finally {
            restoreMdcKey(MDC_SONG_ID_KEY, previousSongId);
        }
    }

    @Transactional
    public EntitySongDTO getSongById(Long id) {
        String previousSongId = MDC.get(MDC_SONG_ID_KEY);
        if (id != null) {
            MDC.put(MDC_SONG_ID_KEY, String.valueOf(id));
        }

        try {
            log.info("Fetching song metadata for id={}", id);
            EntitySong entitySong = repositorySong.findById(id)
                    .orElseThrow(() -> {
                        log.warn("Song metadata not found for id={}", id);
                        return new DataNotFoundException("Song metadata for ID=%d not found".formatted(id));
                    });

            log.debug("Found song metadata for id={}: name='{}'", id, entitySong.getName());
            return EntitySongDTO.fromEntitySong(entitySong);
        } finally {
            restoreMdcKey(MDC_SONG_ID_KEY, previousSongId);
        }
    }

    public List<Long> deleteAllSongById(String data) {
        String previousSongIds = MDC.get(MDC_SONG_IDS_KEY);
        if (data != null && !data.isBlank()) {
            MDC.put(MDC_SONG_IDS_KEY, data.trim());
        }

        try {
            log.info("Requested deletion of song metadata for ids='{}'", data);
            List<Long> ids = Arrays.stream(data.split(",")).map(Long::valueOf).toList();
            List<Long> existingIds = repositorySong.findExistingIds(ids);
            repositorySong.deleteAllByIdInBatch(existingIds);
            log.info("Deleted {} song metadata records: ids={}", existingIds.size(), existingIds);

            return existingIds;
        } finally {
            restoreMdcKey(MDC_SONG_IDS_KEY, previousSongIds);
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