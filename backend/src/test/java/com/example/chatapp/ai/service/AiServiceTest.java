package com.example.chatapp.ai.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.ai.dto.AiDto.*;
import com.example.chatapp.ai.provider.AiProvider;
import com.example.chatapp.ai.repository.AiContextRepository;
import com.example.chatapp.ai.repository.AiContextRepository.*;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.translation.dto.TranslationDto.*;
import com.example.chatapp.translation.repository.TranslationRepository;
import com.example.chatapp.translation.service.TranslationProvider;
import com.example.chatapp.translation.service.TranslationService;
import com.example.chatapp.user.repository.LanguageRepository;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AiServiceTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AiProperties settings = mock(AiProperties.class);
    private final AiContextRepository repo = mock(AiContextRepository.class);
    private final AiProvider provider = mock(AiProvider.class);
    private final LanguageRepository languages = mock(LanguageRepository.class);
    private final AiService ai = new AiService(repo, provider, settings, languages, json);
    private final Prefs prefs = new Prefs(true, true, "vi", 4);
    private final Line first = line(51,"Mình sẽ làm backend ngày 25/12");
    private final Line last = line(52,"Are you coming to the meeting?");
    private final Window window = new Window(List.of(first, last),false);

    private Line line(long id, String text) {
        return new Line(id, 42, 12, "Display Name", text, Instant.parse("2026-12-20T12:00:00Z"), null, 3);
    }

    @BeforeEach
    void setup() {
        when(provider.enabled(anyString())).thenReturn(true);
        when(provider.configured()).thenReturn(true);
        when(repo.preferences(7)).thenReturn(prefs);
        when(settings.maxInputTokens()).thenReturn(6000);
        when(settings.summaryMaxMessages()).thenReturn(200);
        when(settings.smartReplyContextMessages()).thenReturn(8);
        when(settings.ragTopK()).thenReturn(10);
        when(settings.languages()).thenReturn(List.of("vi","en"));
    }

    private void answerWith(String feature, String body, boolean hit) {
        when(provider.call(eq(7L),eq(feature),anyString(),anyString(),any(),anyBoolean(),any(Runnable.class),any()))
                .thenAnswer(invocation -> {
                    if (!hit) invocation.<Runnable>getArgument(6).run();
                    JsonNode result = json.readTree(body);
                    invocation.<Consumer<JsonNode>>getArgument(7).accept(result);
                    return new AiProvider.Result(result, hit);
                });
    }

    @ParameterizedTest
    @EnumSource(com.example.chatapp.ai.dto.AiDto.Mode.class)
    void writingOnlyUsesDraftAndPreservesFormatting(com.example.chatapp.ai.dto.AiDto.Mode mode) {
        answerWith("WRITING","{\"result\":\"Hi [[X1]] [[X2]] [[X3]] [[X4]]\"}",false);
        String draft = "Hi @An https://example.test/a?x=1 CODE 25/12".replace("CODE", Character.toString(96)+"x()"+(char)96);
        assertEquals(draft, ai.rewrite(7,new Rewrite(draft,mode,"en",null)).result());
        verify(repo,times(3)).preferences(7);
        verifyNoMoreInteractions(repo);
    }

    @ParameterizedTest
    @ValueSource(strings = {"OTP: 031425", "mật khẩu là ví dụ", "Bearer abc", "key: sk-123456789012345678901234567890",
            "password=demo","gửi mã xác thực","Your code is 123456","refresh_token: abc","Mã đăng nhập của em"})
    void sensitiveInputsNeverReachModel(String text) {
        assertThrows(ApiException.class,() -> ai.rewrite(7,new Rewrite(text,
                com.example.chatapp.ai.dto.AiDto.Mode.POLITE,"vi",false)));
        assertEquals("",AiText.context(text));
        verify(provider,never()).call(anyLong(),any(),any(),any(),any(),anyBoolean(),any(Runnable.class),any());
    }

    @Test
    void corruptedPlaceholdersInvalidLinksAndOversizeResponsesFailClosed() {
        var safe = AiText.protect("Hi @An 22");
        for (String malformed : List.of("Hi","[[X2]] [[X1]]","[[X1]] [[X1]]","[[X1]] [[X2]] [[X3]]")) {
            assertThrows(ApiException.class,() -> safe.restore(malformed));
        }
        for (String text : List.of("<script>alert(1)</script>","https://bad.test","x".repeat(1001))) {
            assertThrows(ApiException.class,() -> AiText.string(json.valueToTree(text),1000));
        }
    }

    @Test
    void newMessagesWinBudgetAndPrivateLinesNeverAppearInPrompt() {
        var old = line(48,"x ".repeat(900));
        var data = AiEvidence.select(json,7,new Window(List.of(old,line(49,"OTP 123456"),last),false),180,false);
        assertEquals(List.of(last),data.lines());
        assertTrue(data.truncated());
        assertFalse(data.messages().toString().contains("Display Name"));
        assertFalse(data.messages().toString().contains("123456"));
        assertFalse(AiText.context("See https://example.test/a?q=secretvalue").contains("https://"));
    }

    @Test
    void repliesAreShortDistinctAndNeverAnswerAnEarlierMessageInsteadOfASensitiveAnchor() {
        when(repo.recent(7,42,52L,8)).thenReturn(window,
                new Window(List.of(first,line(52,"OTP 123456")),false));
        answerWith("SMART_REPLY","""
                {"suggestions":[{"text":"ok","tone":"NEUTRAL"},{"text":"OK","tone":"NEUTRAL"},
                {"text":"why?","tone":"QUESTION"}]}
                """,false);
        assertEquals("AI_INVALID_RESPONSE",assertThrows(ApiException.class,
                () -> ai.replies(7,42,new Replies(52L,"AUTO",false))).getCode());
        assertEquals("AI_SENSITIVE_CONTENT",assertThrows(ApiException.class,
                () -> ai.replies(7,42,new Replies(52L,"AUTO",false))).getCode());
    }

    @Test
    void summaryCitesOnlyActualSourcesAndRejectsInventedDeadline() {
        var evidence = AiEvidence.select(json,7,window,4000,true);
        String answer = """
                {"overview":"Hạn chót là 25/12","keyPoints":[],"decisions":[],"openQuestions":[],"mentions":[],
                "topics":[],"actionItems":[{"text":"Backend","deadline":"25/12","messageIds":["m2"],"assignee":"u1"}]}
                """;
        var parsed = evidence.summary(42,json.readTree(answer),false);
        assertEquals("51",parsed.sources().getFirst().messageId());
        assertEquals("12",parsed.actionItems().getFirst().assigneeUserId());
        for (String wrong : List.of(answer.replace("25/12","27/12"),answer.replace("m2","m88"),
                answer.replace("m2","m1"),answer.replace("Backend","Thêm 30 ngày"))) {
            assertThrows(ApiException.class,() -> evidence.summary(42,json.readTree(wrong),false));
        }
    }

    @Test
    void localSearchAndLlmAbstentionAreDistinctFromProviderFailure() {
        when(repo.search(7,42,"Tìm lại backend",10)).thenReturn(window);
        var result = ai.ask(7,42,new Ask("Tìm lại backend","vi",false));
        assertEquals("EXTRACTIVE",result.mode());
        assertEquals("Display Name",result.sources().getFirst().senderName());
        var evidence = AiEvidence.select(json,7,window,4000,true);
        assertEquals("NOT_FOUND",evidence.answer(json.readTree("{\"answer\":\"\",\"messageIds\":[]}"),false).mode());
        assertThrows(ApiException.class,() -> evidence.answer(json.readTree("{\"answer\":\"fact\",\"messageIds\":[]}"),false));
        assertThrows(ApiException.class,() -> evidence.answer(json.readTree("{\"answer\":\"a\",\"messageIds\":[\"m77\"]}"),false));
    }

    @Test
    void changedPermissionsDenyEvenCachedOutput() {
        when(repo.search(7,42,"backend?",10)).thenReturn(window);
        answerWith("RAG","{\"answer\":\"backend\",\"messageIds\":[\"m2\"]}",true);
        doThrow(AiText.consent()).when(repo).recheck(7,42,window.lines(),4);
        assertEquals("AI_CONSENT_REQUIRED",assertThrows(ApiException.class,
                () -> ai.ask(7,42,new Ask("backend?","vi",false))).getCode());
        when(repo.preferences(7)).thenReturn(new Prefs(false,false,"vi",5));
        assertThrows(ApiException.class,() -> ai.replies(7,42,new Replies(52L,"AUTO",false)));
        verify(repo,never()).recent(anyLong(),anyLong(),any(),anyInt());
    }

    @Test
    void antiScamKeepsCredentialsLocalAndReturnsUnknownForSparseEvidence() {
        when(repo.message(7,52,false)).thenReturn(line(52,"Ngân hàng yêu cầu OTP 123456 ngay lập tức https://bit.ly/x"),
                line(52,"👍"));
        var result = ai.safety(7,52,new SafetyRequest(true,"vi"));
        assertEquals("LOCAL",result.analysisMode());
        assertEquals("HIGH",result.riskLevel());
        assertTrue(result.signals().size() >= 3);
        assertEquals("UNKNOWN",ai.safety(7,52,new SafetyRequest(false,"vi")).riskLevel());
        verifyNoInteractions(provider);
    }

    @Test
    void standardFallbackOnlyWithExplicitAutoOptIn() {
        var service = mock(AiService.class);
        var translations = mock(TranslationRepository.class);
        var standard = mock(TranslationProvider.class);
        var route = new TranslationService(languages,translations,standard,service);
        var failure = new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"AI_PROVIDER_TIMEOUT","unavailable");
        when(service.translate(7,52,"vi",false)).thenThrow(failure);
        Runnable guard = mock(Runnable.class);
        when(service.fallbackGuard(7,52)).thenReturn(guard);
        when(translations.findVisible(7,52,"vi")).thenReturn(java.util.Optional.of(
                new TranslationRepository.Source("TEXT","hello",true,new Translation("52","vi","en","chào"))));
        var auto = com.example.chatapp.translation.dto.TranslationDto.Mode.AUTO;
        assertThrows(ApiException.class,() -> route.translateRequest(7,52,new Request("vi",auto,false,false)));
        assertEquals("STANDARD",route.translateRequest(7,52,new Request("vi",auto,true,false)).mode());
        doThrow(AiText.consent()).when(service).translate(7,52,"vi",false);
        assertThrows(ApiException.class,() -> route.translateRequest(7,52,new Request("vi",auto,true,false)));
        verify(translations,times(1)).findVisible(7,52,"vi");
        verify(guard).run();
        verifyNoInteractions(standard);
    }
}
