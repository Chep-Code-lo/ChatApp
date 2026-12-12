package com.example.chatapp.media.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chatapp.media.entity.MediaFile;

public interface MediaFileRepository extends JpaRepository<MediaFile, Long> {
    Optional<MediaFile> findByIdAndOwnerID(Long id, Long ownerId);
    
}
