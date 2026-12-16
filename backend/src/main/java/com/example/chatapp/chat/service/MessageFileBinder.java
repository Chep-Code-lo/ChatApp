package com.example.chatapp.chat.service;

import com.example.chatapp.common.dto.AttachmentDto;
import java.util.List;

/** Media implementation must join the caller's transaction and never perform storage I/O here. */
public interface MessageFileBinder {
    /** Keep the original lock result so Media retains ownership and kind information. */
    interface LockedFiles {
        List<AttachmentDto> attachments();
    }

    /** Lock in ascending ID order, validate owner, kind and PENDING, return metadata in request order. */
    LockedFiles lockForMessage(long ownerId, AttachmentDto.Kind kind, List<Long> fileIds);

    /** Update status and attached_at conditionally. Throw on any affected-row mismatch. */
    void markAttached(LockedFiles lockedFiles);
}
