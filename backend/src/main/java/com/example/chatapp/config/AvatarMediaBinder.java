package com.example.chatapp.config;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.service.MediaAttachmentService;
import com.example.chatapp.user.service.UserService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AvatarMediaBinder implements UserService.AvatarMedia {
    private final MediaAttachmentService media;

    @Override
    public long attachOwnedImage(long userId, String fileId) {
        long id;
        try {
            id = Long.parseLong(fileId);
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Mã ảnh không hợp lệ.");
        }
        var locked = media.lockForMessage(userId, AttachmentDto.Kind.IMAGE, List.of(id));
        media.markAttached(locked);
        return id;
    }

    @Override
    public void releaseAvatar(long userId, long fileId) {
        // Access is derived from users.avatar_file_id at read time. Once UserService commits
        // its change, the old image loses public access. Never recycle an ATTACHED file.
    }
}
