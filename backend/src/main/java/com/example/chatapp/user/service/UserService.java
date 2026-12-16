package com.example.chatapp.user.service;

import java.util.Objects;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.UserDto.MyProfile;
import com.example.chatapp.user.dto.UserDto.PublicProfile;
import com.example.chatapp.user.dto.UserDto.UpdateProfileRequest;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

@Service
public class UserService {

    // Media must validate ownership, image type and state, and update file permissions
    // in the caller's transaction. Storage I/O must stay outside the lock.
    public interface AvatarMedia {
        long attachOwnedImage(long userId, String fileId);
        void releaseAvatar(long userId, long fileId);
    }

    private final UserRepository users;
    private final Optional<AvatarMedia> media;

    public UserService(UserRepository users, Optional<AvatarMedia> media) {
        this.users = users;
        this.media = media;
    }

    @Transactional(readOnly = true)
    public MyProfile me(CurrentUser owner) {
        var profile = users.findMyProfileByIdAndStatus(owner.userId(), UserStatus.ACTIVE)
                .orElseThrow(UserService::notFound);
        return new MyProfile(profile.getId().toString(), profile.getDisplayName(), profile.getBio(),
                fileId(profile.getAvatarFileId()), profile.getPhoneNumber(), profile.getEmail());
    }

    @Transactional(readOnly = true)
    public PublicProfile publicProfile(long userId) {
        var profile = users.findPublicProfileByIdAndStatus(userId, UserStatus.ACTIVE)
                .orElseThrow(UserService::notFound);
        return new PublicProfile(profile.getId().toString(), profile.getDisplayName(),
                profile.getBio(), fileId(profile.getAvatarFileId()));
    }

    @Transactional
    public MyProfile update(CurrentUser owner, UpdateProfileRequest request) {
        var user = lockActive(owner);
        if (request.displayName() != null) {
            user.rename(request.displayName());
        }
        if (request.hasBio()) {
            user.updateBio(request.bio());
        }
        return new MyProfile(user.getId().toString(), user.getDisplayName(), user.getBio(),
                fileId(user.getAvatarFileId()), user.getPhoneNumber(), user.getEmail());
    }

    @Transactional
    public void setAvatar(CurrentUser owner, String uploadedFileId) {
        var user = lockActive(owner);
        Long previous = user.getAvatarFileId();
        if (previous != null && previous.toString().equals(uploadedFileId)) {
            return;
        }
        AvatarMedia files = requireMedia();
        long next = files.attachOwnedImage(owner.userId(), uploadedFileId);
        user.updateAvatar(next);
        if (previous != null && previous != next) {
            files.releaseAvatar(owner.userId(), previous);
        }
    }

    @Transactional
    public void removeAvatar(CurrentUser owner) {
        var user = lockActive(owner);
        Long previous = user.getAvatarFileId();
        if (previous != null) {
            AvatarMedia files = requireMedia();
            user.updateAvatar(null);
            files.releaseAvatar(owner.userId(), previous);
        }
    }

    private User lockActive(CurrentUser owner) {
        return users.findWithLockById(owner.userId())
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(UserService::notFound);
    }

    private AvatarMedia requireMedia() {
        return media.orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_UNAVAILABLE", "Dịch vụ ảnh đại diện tạm thời không khả dụng."));
    }

    private static String fileId(Long id) {
        return Objects.toString(id, null);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy hồ sơ.");
    }
}
