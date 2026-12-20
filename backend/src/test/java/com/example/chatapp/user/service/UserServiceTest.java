package com.example.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.UserDto.UpdateProfileRequest;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

class UserServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserService.AvatarMedia files = mock(UserService.AvatarMedia.class);
    private final UserService service = new UserService(users, Optional.of(files));
    private final CurrentUser owner = new CurrentUser(1L, UUID.randomUUID());

    private User prepare(UserStatus status) {
        var user = new User("+84901234567", "an@example.com", "hash", "An");
        ReflectionTestUtils.setField(user, "id", 1L);
        ReflectionTestUtils.setField(user, "status", status);
        user.updateBio("Bio");
        when(users.findWithLockById(1L)).thenReturn(Optional.of(user));
        return user;
    }

    @Test
    void ownProfileUsesAuthenticatedId() {
        var view = mock(UserRepository.MyProfileView.class);
        when(view.getId()).thenReturn(1L);
        when(view.getEmail()).thenReturn("an@example.com");
        when(view.getAvatarFileId()).thenReturn(null);
        when(view.getPhoneNumber()).thenReturn("+84901234567");
        when(users.findMyProfileByIdAndStatus(1L, UserStatus.ACTIVE)).thenReturn(Optional.of(view));
        var result = service.me(owner);
        assertEquals("1", result.userId());
        assertEquals("an@example.com", result.email());
        assertEquals("+84901234567", result.phoneNumber());
        assertNull(result.avatarFileId());
    }

    @Test
    void publicProfileUsesOnlyPublicProjection() {
        var view = mock(UserRepository.PublicProfileView.class);
        when(view.getId()).thenReturn(2L);
        when(view.getAvatarFileId()).thenReturn(18L);
        when(users.findPublicProfileByIdAndStatus(2L, UserStatus.ACTIVE)).thenReturn(Optional.of(view));
        var relation = mock(UserRepository.Relationship.class);
        when(users.relationship(1L, 2L)).thenReturn(relation);
        when(relation.getBlockCount()).thenReturn(1);
        when(relation.getFriendCount()).thenReturn(1);
        when(view.getCoverFileId()).thenReturn(25L);
        var result = service.publicProfile(owner, 2L);
        assertEquals("25", result.coverFileId());
        assertTrue(result.friend());
        assertFalse(result.canContact());
        assertFalse(result.blockedByMe());
        verify(users).relationship(1L, 2L);
        assertEquals("2", result.userId());
        assertEquals("18", result.avatarFileId());
        verify(users).findPublicProfileByIdAndStatus(2L, UserStatus.ACTIVE);
        verifyNoMoreInteractions(users);
    }

    @Test
    void coverHasIndependentOwnershipAndIsIdempotent() {
        var user = prepare(UserStatus.ACTIVE);
        user.updateAvatar(33L);
        when(files.attachOwnedImage(1L, "81")).thenReturn(81L);
        service.changeCover(owner, "81");
        service.changeCover(owner, "81");
        assertEquals(81L, user.getCoverFileId());
        service.changeCover(owner, null);
        assertNull(user.getCoverFileId());
        assertEquals(33L, user.getAvatarFileId());
        verify(files).attachOwnedImage(1L, "81");
        verify(files).releaseAvatar(1L, 81L);
    }

    @Test
    void blockOnlyChangesOwnersDirection() {
        var user = prepare(UserStatus.ACTIVE);
        when(users.findWithLockById(2L)).thenReturn(Optional.of(user));
        service.changeBlock(owner, 2L, true);
        service.changeBlock(owner, 2L, false);
        verify(users).block(1L, 2L);
        verify(users).unblock(1L, 2L);
        assertThrows(ApiException.class, () -> service.changeBlock(owner, 1L, true));
    }

    @Test
    void missingProfilesReturn404() {
        assertEquals("NOT_FOUND", assertThrows(ApiException.class, () -> service.me(owner)).getCode());
        assertEquals(404, assertThrows(ApiException.class, () -> service.publicProfile(owner, 9L)).getStatus().value());
    }

    @Test
    void patchPreservesOmittedFieldsAndCredentials() {
        var user = prepare(UserStatus.ACTIVE);
        user.updateAvatar(33L);
        var patch = new UpdateProfileRequest();
        patch.setDisplayName("Bình");
        var result = service.update(owner, patch);
        assertEquals("Bình", result.displayName());
        assertEquals("Bio", result.bio());
        assertEquals("33", result.avatarFileId());
        assertEquals("hash", user.getPasswordHash());
        assertEquals("an@example.com", result.email());
        assertEquals("+84901234567", result.phoneNumber());
    }

    @Test
    void explicitNullClearsBioOnly() {
        prepare(UserStatus.ACTIVE);
        var patch = new UpdateProfileRequest();
        patch.setBio(null);
        var result = service.update(owner, patch);
        assertNull(result.bio());
        assertEquals("An", result.displayName());
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"PENDING", "DISABLED"})
    void inactiveOwnersCannotWrite(UserStatus state) {
        prepare(state);
        assertThrows(ApiException.class, () -> service.update(owner, new UpdateProfileRequest()));
        assertThrows(ApiException.class, () -> service.setAvatar(owner, "42"));
        assertThrows(ApiException.class, () -> service.removeAvatar(owner));
        verifyNoInteractions(files);
    }

    @Test
    void replacingAvatarReleasesPreviousReference() {
        var user = prepare(UserStatus.ACTIVE);
        user.updateAvatar(7L);
        when(files.attachOwnedImage(1L, "file-8")).thenReturn(8L);
        service.setAvatar(owner, "file-8");
        assertEquals(8L, user.getAvatarFileId());
        verify(files).releaseAvatar(1L, 7L);
    }

    @Test
    void rejectedUploadKeepsCurrentAvatar() {
        var user = prepare(UserStatus.ACTIVE);
        user.updateAvatar(7L);
        when(files.attachOwnedImage(1L, "42")).thenThrow(
                new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Missing"));
        assertThrows(ApiException.class, () -> service.setAvatar(owner, "42"));
        assertEquals(7L, user.getAvatarFileId());
        verify(files, never()).releaseAvatar(anyLong(), anyLong());
    }

    @Test
    void repeatedPutAndDeleteDoNotReleaseTwice() {
        var user = prepare(UserStatus.ACTIVE);
        user.updateAvatar(7L);
        service.setAvatar(owner, "7");
        verifyNoInteractions(files);
        service.removeAvatar(owner);
        service.removeAvatar(owner);
        verify(files).releaseAvatar(1L, 7L);
        assertNull(user.getAvatarFileId());
    }

    @Test
    void missingMediaAdapterDoesNotAllowUnverifiedFiles() {
        var user = prepare(UserStatus.ACTIVE);
        var isolated = new UserService(users, Optional.empty());
        var error = assertThrows(ApiException.class, () -> isolated.setAvatar(owner, "42"));
        assertEquals(503, error.getStatus().value());
        assertNull(user.getAvatarFileId());
    }
}
