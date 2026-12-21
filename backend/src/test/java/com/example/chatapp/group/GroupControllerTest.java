package com.example.chatapp.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.exception.GlobalExceptionHandler;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.group.dto.GroupDtos;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class GroupControllerTest {
    private final GroupService groups = mock(GroupService.class);
    private final ContactService contacts = mock(ContactService.class);
    private final Clock clock = mock(Clock.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new GroupController(groups, contacts, new GroupRateLimit(clock)))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new CurrentUser(7L, UUID.randomUUID()), null, List.of()));
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void joinReturnsCreatedThenOk() throws Exception {
        var detail = new GroupDtos.Detail(null, List.of(), 12L, "Team", null, null, List.of());
        when(groups.join(7L, "abc")).thenReturn(new GroupDtos.JoinResult(detail, true), new GroupDtos.JoinResult(detail, false));
        for (int expected : List.of(201, 200)) {
            mvc.perform(post("/api/v1/groups/join").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"inviteToken\":\"abc\"}"))
                    .andExpect(status().is(expected)).andExpect(jsonPath("$.conversationId").value(12));
        }
    }

    @Test
    void invalidMemberDoesNotReachService() throws Exception {
        mvc.perform(post("/api/v1/groups/12/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[1,-2]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(groups);
    }

    @Test
    void searchHasSlidingWindowWithRetryAfter() throws Exception {
        for (int i = 0; i < 30; i++) mvc.perform(get("/api/v1/users/search?keyword=0901234567")).andExpect(status().isOk());
        when(clock.millis()).thenReturn(59999L, 60000L);
        mvc.perform(get("/api/v1/users/search?keyword=0901234567")).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
        mvc.perform(get("/api/v1/users/search?keyword=0901234567")).andExpect(status().isOk());
        verify(contacts, times(31)).search(7L, "0901234567", null, 20);
    }

    @Test
    void cursorIsBoundToAccountAndFilter() {
        String scope = "members:1:10";
        var result = GroupPage.of(scope, null, 2, 0).result(List.of(2L, 3L, 4L), Long::longValue);
        assertThat(result.items()).containsExactly(2L, 3L);
        assertThat(result.nextCursor()).hasSize(54);
        var next = GroupPage.of(scope, result.nextCursor(), 80, 0);
        assertThat(next.position()).isEqualTo(3L);
        assertThat(next.size()).isEqualTo(50);
        for (String other : List.of("members:2:10", "members:1:11", "friends:1:")) {
            assertThatThrownBy(() -> GroupPage.of(other, result.nextCursor(), 2, 0)).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(() -> GroupPage.of(scope, "bad", 2, 0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> GroupPage.of(scope, null, 0, 0)).isInstanceOf(ApiException.class);
    }
}
