package com.example.chatapp.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.repository.FriendRequestRepository;
import com.example.chatapp.group.repository.GroupReferenceRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContactSearchTest {
    private final GroupReferenceRepository directory = mock(GroupReferenceRepository.class);
    private final ContactService service = new ContactService(directory, mock(FriendRequestRepository.class),
            mock(GroupEvents.class));

    @Test void rejectsNamesAndPartialNumbersBeforeQueryingUsers() {
        for (String input : List.of("Lan", "Lan 0901234567", "09012", "0901234567%", "0901234567@user")) {
            ApiException error = assertThrows(ApiException.class, () -> service.search(7, input, null, 20));
            assertThat(error.getStatus().value()).isEqualTo(400);
        }
        verifyNoInteractions(directory);
    }

    @Test void bothPhoneFormatsLookUpOnlyTheCanonicalNumber() {
        for (String input : List.of("0901234567", " 090 123 4567 ", "+84 (90) 123-4567")) {
            service.search(7, input, null, 20);
        }
        verify(directory, times(3)).searchByPhone(7, "+84901234567", 0, 21);
        verifyNoMoreInteractions(directory);
    }

    @Test void existingFriendsCanStillBeFilteredByName() {
        service.friends(7, "Lan", null, 20);
        verify(directory).friends(7, "Lan", 0, 21);
    }
}
