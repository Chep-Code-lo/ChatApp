package com.example.chatapp.chat;

import com.example.chatapp.chat.controller.ConversationController;
import com.example.chatapp.chat.dto.ConversationDto.Detail;
import com.example.chatapp.chat.dto.ConversationDto.Member;
import com.example.chatapp.chat.dto.ConversationDto.Opened;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.GlobalExceptionHandler;
import com.example.chatapp.common.security.CurrentUser;
import java.time.Instant;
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

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ConversationControllerTest {
    private static final String ROOT = "/api/v1/conversations";
    private final ConversationService service = mock(ConversationService.class);
    private final Summary row = new Summary("17", "DIRECT", "Bình", null, null, 0, Instant.EPOCH);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new CurrentUser(7L, UUID.randomUUID()), null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new ConversationController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void directUsesAuthenticatedOwnerAndReturnsDetail() throws Exception {
        var detail = new Detail(row, List.of(new Member("7", "An", null, null),
                new Member("8", "Bình", null, null)));
        when(service.open(7, 8L)).thenReturn(new Opened(detail, true), new Opened(detail, false));
        mvc.perform(post(ROOT + "/direct").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"8\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.conversationId").value("17"))
                .andExpect(jsonPath("$.name").value("Bình"))
                .andExpect(jsonPath("$.members[1].userId").value("8"));
        mvc.perform(post(ROOT + "/direct").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":8}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.members.length()").value(2));
    }

    @Test
    void listAcceptsDefaultAndFilteredPages() throws Exception {
        when(service.list(7, null, null, 20)).thenReturn(CursorPage.of(List.of(row), "next"));
        when(service.list(7, "Bình", "cursor", 5)).thenReturn(CursorPage.of(List.of(), null));
        mvc.perform(get(ROOT)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].unreadCount").value(0))
                .andExpect(jsonPath("$.hasMore").value(true)).andExpect(jsonPath("$.nextCursor").value("next"));
        mvc.perform(get(ROOT).param("keyword", "Bình").param("cursor", "cursor").param("limit", "5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void rejectsMalformedParametersAndAnonymousAccess() throws Exception {
        mvc.perform(get(ROOT).param("limit", "abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        SecurityContextHolder.clearContext();
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "/direct").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":8}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
