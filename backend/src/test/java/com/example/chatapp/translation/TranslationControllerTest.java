package com.example.chatapp.translation;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.chatapp.common.exception.GlobalExceptionHandler;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.translation.controller.TranslationController;
import com.example.chatapp.translation.dto.TranslationDto.Translation;
import com.example.chatapp.translation.repository.TranslationRepository;
import com.example.chatapp.translation.repository.TranslationRepository.Source;
import com.example.chatapp.translation.service.TranslationProvider;
import com.example.chatapp.translation.service.TranslationService;
import com.example.chatapp.user.entity.Language;
import com.example.chatapp.user.repository.LanguageRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TranslationControllerTest {
    private static final String PATH = "/api/v1/messages/42/translations";
    private static final String BODY = "{\"targetLanguage\":\"vi\"}";
    private final TranslationRepository repository = mock(TranslationRepository.class);
    private final TranslationProvider provider = mock(TranslationProvider.class);
    private final LanguageRepository languages = mock(LanguageRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var controller = new TranslationController(new TranslationService(languages, repository, provider));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new CurrentUser(7L, UUID.randomUUID()), null, List.of()));
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void languageListUsesTheCommonPageEnvelopeAndCapsLimit() throws Exception {
        var language = mock(Language.class);
        when(language.getCode()).thenReturn("vi");
        when(language.getDisplayName()).thenReturn("Tiếng Việt");
        when(languages.findByCodeGreaterThanOrderByCodeAsc("en", Limit.of(51))).thenReturn(List.of(language));
        mvc.perform(get("/api/v1/translation/languages?cursor=en&limit=500"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].code").value("vi"))
                .andExpect(jsonPath("$.items[0].displayName").value("Tiếng Việt"))
                .andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(get("/api/v1/translation/languages?limit=0")).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsClientTextMissingTargetAndMalformedCode() throws Exception {
        for (String bad : List.of("{}", "{\"targetLanguage\":\"en \"}",
                "{\"targetLanguage\":\"vi\",\"text\":\"Substitute\"}")) {
            mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        mvc.perform(get(PATH)).andExpect(status().isBadRequest());
        verifyNoInteractions(repository, provider);
    }

    @Test
    void removedModesCannotSilentlySendTextToLibreTranslate() throws Exception {
        for (String mode : List.of("AI", "AUTO")) {
            mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"targetLanguage\":\"vi\",\"mode\":\"" + mode + "\"}"))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(repository, provider);
    }

    @Test
    void credentialsAreStillBlockedBeforeCallingLibreTranslate() throws Exception {
        when(repository.findVisible(7, 42, "vi")).thenReturn(Optional.of(new Source("TEXT", "OTP 123456", true, null)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("SENSITIVE_CONTENT"));
        verifyNoInteractions(provider);
    }

    @Test
    void cachedResultsRequireMembershipAndAreSharedByGetAndPost() throws Exception {
        Translation cached = new Translation("42", "vi", "en", "Xin chào");
        when(repository.findVisible(7, 42, "vi")).thenReturn(Optional.empty())
                .thenReturn(Optional.of(new Source("TEXT", "Hello", true, cached)));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        mvc.perform(get(PATH).param("targetLanguage", "vi"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translatedText").value("Xin chào"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.messageId").value("42"))
                .andExpect(jsonPath("$.targetLanguage").value("vi")).andExpect(jsonPath("$.sourceLanguage").value("en"));
        verifyNoInteractions(provider);
    }

    @Test
    void getDoesNotTriggerTranslationAndProviderFailureDoesNotWriteAnything() throws Exception {
        when(repository.findVisible(7, 42, "vi")).thenReturn(Optional.of(new Source("TEXT", "Hello", true, null)));
        when(provider.translate("Hello", "vi")).thenThrow(TranslationProvider.unavailable());
        mvc.perform(get(PATH).param("targetLanguage", "vi")).andExpect(status().isNotFound());
        verifyNoInteractions(provider);
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("UPSTREAM_UNAVAILABLE"));
        verify(provider).translate("Hello", "vi");
        verify(repository, never()).saveIfVisible(anyLong(), anyLong(), anyString(), any(), any(), any());
    }
}
