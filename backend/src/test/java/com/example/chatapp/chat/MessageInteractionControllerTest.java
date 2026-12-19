package com.example.chatapp.chat;

import com.example.chatapp.chat.controller.MessageInteractionController;
import com.example.chatapp.chat.dto.ChatMessageDto;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardResult;
import com.example.chatapp.chat.dto.MessageInteractionDto.Reaction;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.chat.service.MessageInteractionService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.GlobalExceptionHandler;
import com.example.chatapp.common.security.CurrentUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MessageInteractionControllerTest {
    private static final String PATH = "/api/v1/messages/42";
    private final MessageInteractionService service = mock(MessageInteractionService.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new MessageInteractionController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var principal = new CurrentUser(12L, UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void forwardReturnsCreatedThenOkAndHidesSourceIds() throws Exception {
        var request = new ForwardRequest(UUID.randomUUID(), List.of("31"));
        var message = new ChatMessageDto.Message("77", "31", new ChatMessageDto.Sender("12", "Sender"),
                UUID.randomUUID().toString(), ChatMessageDto.Type.TEXT, "Xin chào", null,
                new ChatMessageDto.Forward("Author", Instant.EPOCH), List.of(), Map.of(), Instant.now());
        when(service.forward(12, 42, request)).thenReturn(new ForwardResult(List.of(message), true))
                .thenReturn(new ForwardResult(List.of(message), false));
        String body = """
                {"clientRequestId":"%s","conversationIds":["31"]}
                """.formatted(request.clientRequestId());
        for (int status : List.of(201, 200)) {
            mvc.perform(post(PATH + "/forwards").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().is(status)).andExpect(jsonPath("$.hasMore").value(false))
                    .andExpect(jsonPath("$.items[0].messageId").value("77"))
                    .andExpect(jsonPath("$.items[0].forwardedFrom.senderName").value("Author"))
                    .andExpect(jsonPath("$.items[0].forwardedFrom.originalCreatedAt").exists())
                    .andExpect(jsonPath("$.items[0].forwardedFrom.messageId").doesNotExist())
                    .andExpect(jsonPath("$.items[0].forwardedFrom.conversationId").doesNotExist());
        }
    }

    @Test
    void changesOnlyCurrentUsersReactionAndReadsDefaultPage() throws Exception {
        var request = new ReactionRequest("👍🏽");
        when(service.reactions(12, 42, null, 20)).thenReturn(
                CursorPage.of(List.of(new Reaction("12", "Sender", request.emoji())), null));
        mvc.perform(put(PATH + "/reactions/me").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emoji\":\"👍🏽\"}"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(service).react(12, 42, request);
        mvc.perform(get(PATH + "/reactions")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].emoji").value("👍🏽"))
                .andExpect(jsonPath("$.items[0].userId").value("12"))
                .andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(delete(PATH + "/reactions/me")).andExpect(status().isNoContent());
        verify(service).removeReaction(12, 42);
    }

    @Test
    void invalidInputAndMissingPrincipalUseTheCommonErrorEnvelope() throws Exception {
        mvc.perform(put(PATH + "/reactions/me").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emoji\":\"👍👍\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        mvc.perform(post(PATH + "/forwards").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        SecurityContextHolder.clearContext();
        mvc.perform(get(PATH + "/reactions")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        verifyNoInteractions(service);
    }
}
