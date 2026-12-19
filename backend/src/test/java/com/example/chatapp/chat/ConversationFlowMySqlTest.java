package com.example.chatapp.chat;

import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.GroupService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Run only on an isolated schema initialized from database/schema.sql. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${CHAT_SEND_TEST_DB_URL}", "spring.datasource.username=${CHAT_SEND_TEST_DB_USER}",
        "spring.datasource.password=${CHAT_SEND_TEST_DB_PASSWORD}",
        "SESSION_JWT_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "FCM_SERVICE_ACCOUNT="})
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
class ConversationFlowMySqlTest {
    @TempDir static Path storage;

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", () -> storage.toString());
    }

    @Autowired JdbcClient db;
    @Autowired ConversationService service;
    @Autowired MessageSendService send;
    @Autowired SessionService sessions;
    @Autowired GroupService groups;
    @Autowired JsonMapper json;
    @Value("${local.server.port}") int port;
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void directReadSearchAndResyncOverHttp() throws Exception {
        long a = user("An"), b = user("Bình"), outsider = user("Other");
        String token = sessions.create(a).accessToken();
        String stranger = sessions.create(outsider).accessToken();
        String direct = "/conversations/direct";
        var opened = request(token, "POST", direct, Map.of("userId", b), 201);
        String id = opened.path("conversationId").asString();
        assertThat(opened.path("name").asString()).isEqualTo("Bình");
        assertThat(request(token, "POST", direct, Map.of("userId", b), 200)
                .path("conversationId").asString()).isEqualTo(id);
        request(token, "POST", direct, Map.of("userId", a), 400);

        long conversation = Long.parseLong(id);
        String detail = "/conversations/" + id;
        String history = detail + "/messages";
        long first = send(b, conversation, "Chào 100% nhé");
        long second = send(b, conversation, "Chào 1000 nhé");
        var latest = get(token, history + "?limit=1", 200);
        assertThat(latest.at("/items/0/messageId").asString()).isEqualTo(Long.toString(second));
        String sync = latest.path("syncCursor").asString();
        String before = latest.path("nextCursor").asString();
        assertThat(get(token, history + "?before=" + before, 200)
                .at("/items/0/messageId").asString()).isEqualTo(Long.toString(first));
        get(token, history + "?before=" + sync, 400);
        get(token, history + "?after=" + before, 400);
        get(token, history + "?before=" + before + "&after=" + sync, 400);
        long third = send(b, conversation, "Tiếp");
        long fourth = send(a, conversation, "Xong");
        var catchup = get(token, history + "?after=" + sync + "&limit=1", 200);
        assertThat(catchup.at("/items/0/messageId").asString()).isEqualTo(Long.toString(third));
        assertThat(catchup.path("nextCursor")).isEqualTo(catchup.path("syncCursor"));
        var next = get(token, history + "?after=" + catchup.path("nextCursor").asString(), 200);
        assertThat(next.at("/items/0/messageId").asString()).isEqualTo(Long.toString(fourth));
        assertThat(next.path("hasMore").asBoolean()).isFalse();
        assertThat(get(token, history + "?after=" + next.path("syncCursor").asString(), 200)
                .path("syncCursor").isNull()).isTrue();

        var list = get(token, "/conversations?keyword=binh", 200);
        assertThat(list.at("/items/0/unreadCount").asInt()).isEqualTo(3);
        assertThat(list.at("/items/0/lastMessage/messageId").asString()).isEqualTo(Long.toString(fourth));
        assertThat(get(token, history + "/search?keyword=chao", 200).path("items").size()).isEqualTo(2);
        assertThat(get(token, history + "/search?keyword=100%25", 200).path("items").size()).isOne();
        get(token, history + "/search?keyword=x", 400);
        get(token, history + "/search?keyword=" + "x".repeat(101), 400);
        get(token, "/conversations?keyword=" + "x".repeat(101), 400);
        assertThat(get(token, "/messages/" + first, 200).path("text").asString()).isEqualTo("Chào 100% nhé");
        for (String path : List.of(detail, history, history + "/search?keyword=chao", "/messages/" + first)) {
            get(stranger, path, 404);
        }
        request(stranger, "PUT", detail + "/read", Map.of("lastReadMessageId", first), 404);
        request(token, "PUT", detail + "/read", Map.of("lastReadMessageId", second), 204);
        request(token, "PUT", detail + "/read", Map.of("lastReadMessageId", first), 204);
        var updated = get(token, detail, 200);
        assertThat(updated.path("unreadCount").asInt()).isOne();
        assertThat(updated.at("/members/0/lastReadMessageId").asString()).isEqualTo(Long.toString(second));
        long other = Long.parseLong(service.open(a, outsider).conversation().conversationId());
        long foreign = send(a, other, "Private");
        request(token, "PUT", detail + "/read", Map.of("lastReadMessageId", foreign), 404);
        var page = get(token, "/conversations?limit=1", 200);
        String cursor = page.path("nextCursor").asString();
        assertThat(get(token, "/conversations?limit=1&cursor=" + cursor, 200)
                .at("/items/0/conversationId")).isNotEqualTo(page.at("/items/0/conversationId"));
        get(token, "/conversations?keyword=binh&cursor=" + cursor, 400);
    }

    @Test
    void concurrentOpenAndReadNeverCreateDuplicatesOrMoveBackward() throws Exception {
        long a = user("An"), b = user("Bình");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new CyclicBarrier(2);
            var left = workers.submit(() -> { barrier.await(); return service.open(a, b); });
            var right = workers.submit(() -> { barrier.await(); return service.open(b, a); });
            var one = left.get(10, TimeUnit.SECONDS);
            var two = right.get(10, TimeUnit.SECONDS);
            assertThat(one.created()).isNotEqualTo(two.created());
            assertThat(one.conversation().conversationId()).isEqualTo(two.conversation().conversationId());
            long id = Long.parseLong(one.conversation().conversationId());
            long first = send(a, id, "one"), last = send(a, id, "two");
            var old = workers.submit(() -> { barrier.await(); service.read(b, id, first); return true; });
            var recent = workers.submit(() -> { barrier.await(); service.read(b, id, last); return true; });
            old.get(10, TimeUnit.SECONDS);
            recent.get(10, TimeUnit.SECONDS);
            var view = service.detail(b, id);
            assertThat(view.unreadCount()).isZero();
            assertThat(view.members().getLast().lastReadMessageId()).isEqualTo(Long.toString(last));
        }
    }

    @Test
    void realtimeViewsArePersonalizedAndRemovedMembersLoseAccess() throws Exception {
        long a = user("An"), b = user("Bình"), c = user("Chi");
        try (var peer = new Device(sessions.create(b).accessToken())) {
            long direct = Long.parseLong(service.open(a, b).conversation().conversationId());
            assertThat(peer.receive("conversation.updated").path("name").asString()).isEqualTo("An");
            service.open(b, a);
            long message = send(a, direct, "Hello");
            assertThat(peer.receive("message.created").path("messageId").asString()).isEqualTo(Long.toString(message));
            var update = peer.receive("conversation.updated");
            assertThat(update.path("unreadCount").asInt()).isOne();
            assertThat(update.at("/lastMessage/text").asString()).isEqualTo("Hello");
            service.read(b, direct, message);
            assertThat(peer.receive("conversation.read").path("lastReadMessageId").asString())
                    .isEqualTo(Long.toString(message));
            service.read(b, direct, message);
            db.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?),(?,?)").params(a, b, a, c).update();
            groups.create(a, "Nhóm", List.of(b, c), null);
            var group = peer.receive("conversation.updated");
            assertThat(group.path("name").asString()).isEqualTo("Nhóm");
            long id = Long.parseLong(group.path("conversationId").asString());
            long groupMessage = send(a, id, "Welcome");
            assertThat(service.message(b, groupMessage).text()).isEqualTo("Welcome");
            groups.removeMember(a, id, b);
            assertThatThrownBy(() -> service.history(b, id, null, null, 20)).isInstanceOf(ApiException.class);
            assertThatThrownBy(() -> service.message(b, groupMessage)).isInstanceOf(ApiException.class);
        }
    }

    private long user(String name) {
        var key = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?,'test',?,'ACTIVE')
                """).params("+84" + String.format("%010d", ThreadLocalRandom.current().nextLong(10000000000L)),
                UUID.randomUUID() + "@example.org", name).update(key);
        return key.getKey().longValue();
    }

    private long send(long user, long conversation, String text) {
        var body = new Send(UUID.randomUUID(), Type.TEXT, text, null, List.of());
        return Long.parseLong(send.send(user, conversation, body).message().messageId());
    }

    private JsonNode get(String token, String path, int expected) throws Exception {
        return request(token, "GET", path, null, expected);
    }

    private JsonNode request(String token, String method, String path, Object body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s: %s", method, path, response.body()).isEqualTo(expected);
        if (expected == 204) {
            assertThat(response.body()).isEmpty();
            return null;
        }
        return json.readTree(response.body());
    }

    private class Device implements WebSocket.Listener, AutoCloseable {
        private final WebSocket socket;
        private final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();

        Device(String token) throws Exception {
            socket = client.newWebSocketBuilder().header("Authorization", "Bearer " + token)
                    .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws"), this).get(10, TimeUnit.SECONDS);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            frames.add(data.toString());
            socket.request(1);
            return null;
        }

        JsonNode receive(String expected) throws Exception {
            String frame = frames.poll(5, TimeUnit.SECONDS);
            assertThat(frame).as(expected).isNotNull();
            var envelope = json.readTree(frame);
            assertThat(envelope.path("type").asString()).isEqualTo(expected);
            return envelope.path("data");
        }

        @Override public void close() {
            socket.abort();
        }
    }
}
