package com.example.chatapp.config;

import com.example.chatapp.chat.service.MessageFileBinder;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.media.service.MediaAttachmentService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ChatMediaBinder implements MessageFileBinder {
    private final MediaAttachmentService media;

    private record Lock(MediaAttachmentService.LockedFiles value) implements LockedFiles {
        public List<AttachmentDto> attachments() {
            return value.attachments();
        }
    }

    @Override
    public LockedFiles lockForMessage(long ownerId, AttachmentDto.Kind kind, List<Long> fileIds) {
        return new Lock(media.lockForMessage(ownerId, kind, fileIds));
    }

    @Override
    public void markAttached(LockedFiles files) {
        if (!(files instanceof Lock lock)) {
            throw new IllegalArgumentException("Invalid media lock");
        }
        media.markAttached(lock.value());
    }
}
