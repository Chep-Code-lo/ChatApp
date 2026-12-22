package com.example.chatapp.config;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.auth.service.PasswordService.AccountDisabled;
import com.example.chatapp.media.service.MediaAttachmentService;
import com.example.chatapp.user.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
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
        return media.attachOwnedImage(userId, id);
    }

    @Override
    public void releaseAvatar(long userId, long fileId) {
        media.releaseImage(fileId);
    }

    @EventListener
    public void releaseProfileImages(AccountDisabled event) {
        media.releaseImage(event.avatar());
        if (!java.util.Objects.equals(event.avatar(), event.cover())) media.releaseImage(event.cover());
    }
}
