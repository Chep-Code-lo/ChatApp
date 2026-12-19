package com.example.chatapp.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.chatapp.chat.dto.DirectChatDto.Send;
import com.example.chatapp.chat.dto.DirectCallDto.Action;
import com.example.chatapp.chat.dto.DirectCallDto.Signal;
import com.example.chatapp.chat.service.DirectCallService;
import com.example.chatapp.chat.service.DirectChatService;
import com.example.chatapp.chat.service.DirectVoiceService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AccessTokenFilter;
import com.example.chatapp.common.security.AccessTokenVerifier;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.common.security.RestAuthenticationEntryPoint;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@EnabledIfEnvironmentVariable(named = "DIRECT_CHAT_TEST_DB_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${DIRECT_CHAT_TEST_DB_URL}",
        "spring.datasource.username=${DIRECT_CHAT_TEST_DB_USER:root}",
        "spring.datasource.password=${DIRECT_CHAT_TEST_DB_PASSWORD:}",
        "spring.servlet.multipart.max-request-size=12MB"
})
@Import(DirectChatMySqlTest.TestAuth.class)
class DirectChatMySqlTest {
    @LocalServerPort int port;
    @Autowired DirectChatService chat;
    @Autowired DirectVoiceService voice;
    @Autowired DirectCallService calls;
    @Autowired com.example.chatapp.call.service.CallService control;
    @Autowired JdbcClient jdbc;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAuth {
        @Bean
        @Primary
        AccessTokenVerifier directChatTestVerifier(JdbcClient jdbc) {
            return token -> {
                UUID session;
                try {
                    session = UUID.fromString(token);
                } catch (IllegalArgumentException invalid) {
                    throw new BadCredentialsException("Invalid test credential");
                }
                return jdbc.sql("SELECT user_id FROM auth_sessions WHERE id = :id AND revoked_at IS NULL")
                        .param("id", session.toString()).query(Long.class).optional()
                        .map(id -> new CurrentUser(id, session))
                        .orElseThrow(() -> new BadCredentialsException("Unknown test credential"));
            };
        }

        @Bean
        @Order(1)
        SecurityFilterChain directChatTestFilter(HttpSecurity http, AccessTokenVerifier verifier,
                                                RestAuthenticationEntryPoint unauthorized) throws Exception {
            var tokenFilter = new AccessTokenFilter(verifier, unauthorized);
            return http.securityMatcher("/api/v1/direct-chat/**").csrf(AbstractHttpConfigurer::disable)
                    .sessionManagement(state -> state.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized))
                    .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                    .addFilterBefore(tokenFilter, UsernamePasswordAuthenticationFilter.class)
                    .build();
        }
    }

    @Test
    void concurrentOpenAndRetryProduceOneConversationAndOneMessage() throws Exception {
        long first = fixture("Đặng Minh");
        long second = fixture("Nguyễn Hà");
        long outsider = fixture("Outsider");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var fromFirst = workers.submit(() -> chat.open(first, second));
            var fromSecond = workers.submit(() -> chat.open(second, first));
            long id = fromFirst.get(10, TimeUnit.SECONDS).conversationId();
            assertThat(fromSecond.get(10, TimeUnit.SECONDS).conversationId()).isEqualTo(id);

            var input = new Send(UUID.randomUUID(), "Hello 100%");
            var send = workers.submit(() -> chat.send(first, id, input));
            var retry = workers.submit(() -> chat.send(first, id, input));
            long message = send.get(10, TimeUnit.SECONDS).messageId();
            assertThat(retry.get(10, TimeUnit.SECONDS).messageId()).isEqualTo(message);
            assertThat(chat.conversation(second, id).unreadCount()).isEqualTo(1);
            assertThat(chat.read(second, id, message).unreadCount()).isZero();

            long newer = chat.send(first, id, new Send(UUID.randomUUID(), "HELLO again")).messageId();
            assertThat(chat.read(second, id, message).unreadCount()).isEqualTo(1);
            var page = chat.messages(second, id, null, null, null, 1);
            assertThat(page.items().getFirst().messageId()).isEqualTo(newer);
            assertThat(chat.messages(second, id, page.nextCursor(), null, "100%", 1)
                    .items().getFirst().messageId()).isEqualTo(message);
            assertThat(chat.messages(second, id, null, Long.toString(message), null, 1)
                    .items().getFirst().messageId()).isEqualTo(newer);
            assertThat(chat.users(first, "nguyen ha", null, 100).items())
                    .anyMatch(user -> user.userId() == second);
            assertThat(chat.conversations(first, "nguyen", null, 10).items())
                    .anyMatch(conversation -> conversation.conversationId() == id);
            assertThat(chat.searchMessages(second, "hello", null, 10).items())
                    .extracting(item -> item.messageId()).containsExactly(newer, message);
            assertThat(chat.searchMessages(outsider, "hello", null, 10).items()).isEmpty();
            assertThatThrownBy(() -> chat.messages(outsider, id, null, null, "hello", 10))
                    .isInstanceOfSatisfying(ApiException.class,
                            failure -> assertThat(failure.getCode()).isEqualTo("DIRECT_CHAT_NOT_FOUND"));
        }
    }

    @Test
    void voiceIsValidatedDeduplicatedAndRestrictedToParticipants() throws Exception {
        long sender = fixture("Voice Sender");
        long receiver = fixture("Voice Receiver");
        long outsider = fixture("Voice Outsider");
        long conversation = chat.open(sender, receiver).conversationId();
        UUID request = UUID.randomUUID();
        var invalid = new MockMultipartFile("audio", "voice.m4a", "audio/mp4", new byte[]{1, 2, 3});
        assertThatThrownBy(() -> voice.send(sender, conversation, request, invalid))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("INVALID_VOICE"));

        byte[] recording = voiceContainer();
        var input = new MockMultipartFile("audio", "../untrusted.m4a", "application/octet-stream", recording);
        var saved = voice.send(sender, conversation, request, input);
        assertThat(saved.type()).isEqualTo("VOICE");
        assertThat(saved.voice().durationMs()).isEqualTo(1_000);
        assertThat(voice.send(sender, conversation, request, input).messageId()).isEqualTo(saved.messageId());
        assertThat(chat.conversation(receiver, conversation).unreadCount()).isEqualTo(1);
        assertThat(chat.searchMessages(receiver, "voice", null, 30).items()).isEmpty();
        try (var stream = voice.playback(receiver, conversation, saved.messageId()).resource().getInputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(recording);
        }
        assertThatThrownBy(() -> voice.playback(outsider, conversation, saved.messageId()))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("DIRECT_CHAT_NOT_FOUND"));
    }

    @Test
    void callsEnforceParticipantSessionAndReleaseBusySlots() {
        CurrentUser caller = session(fixture("Caller"));
        CurrentUser callee = session(fixture("Callee"));
        CurrentUser outsider = session(fixture("Call Outsider"));
        long conversation = chat.open(caller.userId(), callee.userId()).conversationId();
        long other = chat.open(outsider.userId(), callee.userId()).conversationId();
        UUID request = UUID.randomUUID();
        assertThatThrownBy(() -> calls.start(caller, conversation, request))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.getCode()).isEqualTo("FORBIDDEN"));
        for (var friend : java.util.List.of(caller, outsider)) {
            jdbc.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?)")
                    .params(Math.min(friend.userId(), callee.userId()), Math.max(friend.userId(), callee.userId())).update();
        }
        var started = calls.start(caller, conversation, request);
        long id = started.callId();
        assertThat(calls.start(caller, conversation, request).callId()).isEqualTo(id);
        assertThatThrownBy(() -> calls.start(outsider, other, UUID.randomUUID()))
                .isInstanceOfSatisfying(ApiException.class, failure -> assertThat(failure.getCode()).isEqualTo("CALL_BUSY"));
        assertThatThrownBy(() -> calls.update(caller, id, Action.ACCEPT)).isInstanceOf(ApiException.class);
        assertThat(calls.update(callee, id, Action.ACCEPT).status()).isEqualTo("ACCEPTED");
        assertThatThrownBy(() -> calls.relay(outsider, new Signal(id, "OFFER", "sdp")))
                .isInstanceOf(ApiException.class);
        assertThat(calls.relay(caller, new Signal(id, "OFFER", "sdp")).session()).isEqualTo(callee.sessionId().toString());
        assertThat(calls.update(caller, id, Action.CONNECTED).status()).isEqualTo("ACCEPTED");
        assertThat(calls.update(callee, id, Action.CONNECTED).status()).isEqualTo("CONNECTED");
        assertThat(calls.update(callee, id, Action.END).status()).isEqualTo("ENDED");
        var next = calls.start(outsider, other, UUID.randomUUID());
        jdbc.sql("UPDATE calls SET ring_expires_at = UTC_TIMESTAMP(3) WHERE id = :id").param("id", next.callId()).update();
        control.deadlines();
        assertThat(calls.get(callee.userId(), next.callId()).status()).isEqualTo("MISSED");
        assertThat(calls.active(callee.userId())).isNull();
    }

    @Test
    void securedHttpSendBroadcastsToParticipantAfterCommit() throws Exception {
        CurrentUser sender = session(fixture("HTTP Sender"));
        CurrentUser receiver = session(fixture("Socket Receiver"));
        CurrentUser outsider = session(fixture("Socket Outsider"));
        long conversation = chat.open(sender.userId(), receiver.userId()).conversationId();
        String base = "127.0.0.1:" + port + "/api/v1/direct-chat";
        URI messages = URI.create("http://" + base + "/conversations/" + conversation + "/messages");
        var received = new CompletableFuture<String>();
        var unrelated = new CompletableFuture<String>();
        try (var http = HttpClient.newHttpClient()) {
            assertThat(http.send(HttpRequest.newBuilder(messages).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            URI events = URI.create("ws://" + base + "/events");
            WebSocket recipient = subscribe(http, events, receiver, received);
            WebSocket nonParticipant = subscribe(http, events, outsider, unrelated);
            try {
                String input = "{\"clientMessageId\":\"" + UUID.randomUUID() + "\",\"originalText\":\"Committed\"}";
                var response = http.send(HttpRequest.newBuilder(messages)
                        .header("Authorization", "Bearer " + sender.sessionId())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(input)).build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(received.get(5, TimeUnit.SECONDS))
                        .contains("DIRECT_CHAT_CHANGED", "\"conversationId\":" + conversation);
                assertThat(chat.messages(receiver.userId(), conversation, null, null, null, 30).items())
                        .extracting(item -> item.originalText()).containsExactly("Committed");
                assertThatThrownBy(() -> unrelated.get(300, TimeUnit.MILLISECONDS))
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
            } finally {
                recipient.abort();
                nonParticipant.abort();
            }
        }
    }

    private static WebSocket subscribe(HttpClient http, URI events, CurrentUser user,
                                       CompletableFuture<String> received) throws Exception {
        return http.newWebSocketBuilder().header("Authorization", "Bearer " + user.sessionId())
                .buildAsync(events, new WebSocket.Listener() {
                    private final StringBuilder message = new StringBuilder();

                    @Override
                    public java.util.concurrent.CompletionStage<?> onText(WebSocket socket, CharSequence text,
                                                                         boolean last) {
                        message.append(text);
                        if (last) {
                            received.complete(message.toString());
                        }
                        socket.request(1);
                        return null;
                    }
                }).get(5, TimeUnit.SECONDS);
    }

    private CurrentUser session(long user) {
        UUID session = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO auth_sessions (id, user_id, refresh_token_hash, expires_at)
                VALUES (:id, :user, SHA2(:id, 256), UTC_TIMESTAMP(3) + INTERVAL 1 HOUR)
                """).param("id", session.toString()).param("user", user).update();
        return new CurrentUser(user, session);
    }

    private static byte[] voiceContainer() {
        byte[] ftyp = box("ftyp", "M4A     ".getBytes(StandardCharsets.US_ASCII));
        byte[] mdhd = box("mdhd", ByteBuffer.allocate(20).putInt(12, 1_000).putInt(16, 1_000).array());
        byte[] hdlr = box("hdlr", new byte[8], "soun".getBytes(StandardCharsets.US_ASCII));
        byte[] stsd = box("stsd", ByteBuffer.allocate(44).putInt(4, 1).putInt(8, 36)
                .putInt(12, 0x6d703461).array());
        byte[] stsz = box("stsz", ByteBuffer.allocate(12).putInt(4, 1).putInt(8, 1).array());
        byte[] moov = box("moov", box("trak", box("mdia", mdhd, hdlr, box("minf", box("stbl", stsd, stsz)))));
        return ByteBuffer.allocate(ftyp.length + moov.length + 9)
                .put(ftyp).put(moov).put(box("mdat", new byte[]{1})).array();
    }

    private static byte[] box(String name, byte[]... contents) {
        int size = 8 + java.util.Arrays.stream(contents).mapToInt(bytes -> bytes.length).sum();
        ByteBuffer buffer = ByteBuffer.allocate(size).putInt(size).put(name.getBytes(StandardCharsets.US_ASCII));
        for (byte[] bytes : contents) {
            buffer.put(bytes);
        }
        return buffer.array();
    }

    private long fixture(String name) {
        UUID id = UUID.randomUUID();
        String phone = "+84" + String.format("%09d", Math.floorMod(id.getLeastSignificantBits(), 1_000_000_000L));
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO users (phone_number, email, password_hash, display_name, status)
                VALUES (:phone, :email, 'integration-fixture', :name, 'ACTIVE')
                """).param("phone", phone).param("email", id + "@example.invalid").param("name", name).update(keys);
        return keys.getKey().longValue();
    }
}
