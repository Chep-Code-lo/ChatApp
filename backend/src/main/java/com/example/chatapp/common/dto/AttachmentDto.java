package com.example.chatapp.common.dto;

public record AttachmentDto(
        String fileId,
        Kind kind,
        String originalName,
        String mimeType,
        long sizeBytes,
        Long durationMs,
        Integer width,
        Integer height,
        boolean thumbnailAvailable
) {

    public enum Kind {
        IMAGE,
        VIDEO,
        FILE,
        VOICE
    }
}