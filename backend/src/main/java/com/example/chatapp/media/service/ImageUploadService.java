package com.example.chatapp.media.service;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.media.entity.MediaFile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class ImageUploadService {
    private final MediaService media;

    public AttachmentDto upload(CurrentUser user, MultipartFile file) {
        return media.upload(user.userId(), file, MediaFile.Kind.IMAGE, null);
    }
}
