package com.example.chatapp.config;

import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.call.service.CallService;
import com.example.chatapp.chat.dto.ChatMessageDto;
import com.example.chatapp.chat.service.DirectVoiceService;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.AttachmentGallery;
import com.example.chatapp.media.service.MediaService;
import com.example.chatapp.media.storage.LocalFileStorage;
import com.example.chatapp.realtime.SocketRegistry;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

/** Run only on a disposable MySQL schema initialized from database/schema.sql. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.forward-headers-strategy=native", "server.tomcat.remoteip.internal-proxies=127[.]0[.]0[.]1",
        "spring.datasource.url=${CHAT_SEND_TEST_DB_URL}", "spring.datasource.username=${CHAT_SEND_TEST_DB_USER}",
        "spring.datasource.password=${CHAT_SEND_TEST_DB_PASSWORD}",
        "SESSION_JWT_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "FCM_SERVICE_ACCOUNT="})
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
@org.springframework.context.annotation.Import(BackendFlowMySqlTest.AddressTestConfig.class)
class BackendFlowMySqlTest {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    static class AddressTestConfig {
        @org.springframework.context.annotation.Bean
        org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> addressProbe() {
            var bean = new org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter>();
            bean.setOrder(Integer.MIN_VALUE);
            bean.addUrlPatterns("/test/client-address");
            bean.setFilter((request, response, chain) -> response.getWriter().write(request.getRemoteAddr()));
            return bean;
        }
    }

    @Test
    void nativeProxySeparatesClientAddressesBeforeAuthLimits() throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + "/test/client-address");
        for (String address : List.of("192.0.2.31", "192.0.2.32")) {
            var result = send(HttpRequest.newBuilder(uri).header("X-Forwarded-For", address));
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(new String(result.body(), java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo(address);
        }
    }

    @TempDir static Path uploads;

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry properties) {
        properties.add("app.storage.root", () -> uploads.toString());
    }

    @Autowired JdbcClient sql;
    @Autowired SessionService sessions;
    @Autowired CallService calls;
    @Autowired MessageSendService messages;
    @Autowired MediaService media;
    @Autowired com.example.chatapp.user.service.UserService profiles;
    @Autowired AttachmentGallery gallery;
    @Autowired ApplicationEventPublisher events;
    @Autowired JsonMapper json;
    @Autowired TransactionTemplate tx;

    @Value("${local.server.port}")
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @Autowired com.example.chatapp.media.service.StorageQuota storageQuota;

    @Test
    void quotaIncludesPendingAndAttachedFilesAndBlockedProfilesArePrivate() {
        long owner = user(), other = user();
        long avatar = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key,status,attached_at)
                VALUES (?,'IMAGE','profile.jpg','image/jpeg',1024,?,'ATTACHED',UTC_TIMESTAMP(3))
                """, owner, "photo-" + UUID.randomUUID());
        sql.sql("UPDATE users SET avatar_file_id=?,cover_file_id=? WHERE id=?").params(avatar, avatar, owner).update();
        assertThat(media.readable(other, avatar).getId()).isEqualTo(avatar);
        for (var pair : List.of(List.of(owner, other), List.of(other, owner))) {
            sql.sql("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (?,?)").params(pair.get(0), pair.get(1)).update();
            assertThatThrownBy(() -> media.readable(other, avatar)).isInstanceOfSatisfying(ApiException.class,
                    e -> assertThat(e.getStatus().value()).isEqualTo(404));
            assertThat(media.readable(owner, avatar).getId()).isEqualTo(avatar);
            sql.sql("DELETE FROM user_blocks WHERE blocker_id=? AND blocked_id=?").params(pair.get(0), pair.get(1)).update();
        }
        long pending = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key,status)
                VALUES (?,'FILE','doc.pdf','application/pdf',100,?,'PENDING')
                """, owner, "doc-" + UUID.randomUUID());
        var quota = new com.example.chatapp.media.service.StorageQuota(sql,
                org.springframework.util.unit.DataSize.ofBytes(1200));
        quota.check(owner, 76);
        assertThatThrownBy(() -> quota.check(owner, 77)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getCode()).isEqualTo("STORAGE_QUOTA_EXCEEDED"));
        sql.sql("DELETE FROM files WHERE id=?").param(pending).update();
        quota.check(owner, 176);
        tx.executeWithoutResult(status -> storageQuota.lockAndCheck(owner, 1));
    }

    @Test
    void cleanupRespectsSharedReferencesAndRollbackAndReclaimsLegacyImages() throws Exception {
        var owner = device(user());
        String key = "upload-" + UUID.randomUUID() + ".bin";
        var path = storage.resolve(key);
        Files.write(path, new byte[]{1, 2, 3});
        long photo = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key,status,attached_at)
                VALUES (?,'IMAGE','profile.jpg','image/jpeg',3,?,'ATTACHED',UTC_TIMESTAMP(3))
                """, owner.userId(), key);
        sql.sql("UPDATE users SET avatar_file_id=?,cover_file_id=? WHERE id=?").params(photo, photo, owner.userId()).update();
        profiles.removeAvatar(owner);
        media.cleanExpired();
        assertThat(path).exists();
        tx.executeWithoutResult(status -> {
            profiles.changeCover(owner, null);
            assertThat(path).exists();
            status.setRollbackOnly();
        });
        assertThat(media.readable(owner.userId(), photo).getId()).isEqualTo(photo);
        assertThat(path).exists();
        profiles.changeCover(owner, null);
        assertThat(path).doesNotExist();
        Files.write(path, new byte[]{1, 2, 3});
        long abandoned = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key,status,attached_at)
                VALUES (?,'IMAGE','old.jpg','image/jpeg',3,?,'ATTACHED',UTC_TIMESTAMP(3))
                """, owner.userId(), key);
        media.cleanExpired();
        assertThat(path).doesNotExist();
        assertThat(sql.sql("SELECT COUNT(*) FROM files WHERE id=?").param(abandoned).query(Long.class).single()).isZero();
    }

    @Test
    void concurrentUploadsCannotBothSpendTheSameRemainingSpace() throws Exception {
        long owner = user();
        var quota = new com.example.chatapp.media.service.StorageQuota(sql,
                org.springframework.util.unit.DataSize.ofBytes(100));
        var start = new java.util.concurrent.CyclicBarrier(2);
        Callable<Boolean> upload = () -> {
            start.await(5, TimeUnit.SECONDS);
            try {
                tx.executeWithoutResult(status -> {
                    quota.lockAndCheck(owner, 70);
                    insert("""
                            INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key)
                            VALUES (?,'FILE','doc.pdf','application/pdf',70,?)
                            """, owner, "doc-" + UUID.randomUUID());
                });
                return true;
            } catch (ApiException failure) {
                assertThat(failure.getCode()).isEqualTo("STORAGE_QUOTA_EXCEEDED");
                return false;
            }
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(upload);
            var second = executor.submit(upload);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    void loopbackHealthChecksDatabaseAndUploadDirectoryWithoutExposingConfiguration() throws Exception {
        var response = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/health")));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).toString()).isEqualTo("{\"status\":\"UP\"}");
        assertThat(response.headers().firstValue("X-Request-Id")).isPresent();
    }

    private HttpRequest.Builder api(String path, String token) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + token);
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MEDIA_TOOLS_TEST", matches = "true")
    void realVoiceMultipartAndRanges(@TempDir Path temp) throws Exception {
        long owner = user();
        String token = sessions.create(owner).accessToken();
        var m4a = temp.resolve("voice.m4a");
        generateMedia(m4a, "sine=frequency=440:duration=1", "-c:a", "aac");
        byte[] audio = Files.readAllBytes(m4a);
        long peer = user();
        long conversation = insert("INSERT INTO conversations(type,created_by) VALUES ('DIRECT',?)", owner);
        sql.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(conversation,owner,conversation,peer).update();
        sql.sql("INSERT INTO direct_conversations(conversation_id,user_low,user_high) VALUES (?,?,?)")
                .params(conversation,owner,peer).update();
        var old = legacy.send(owner, conversation, UUID.randomUUID(),
                new MockMultipartFile("audio", "voice.m4a", "audio/mp4", audio));
        long oldId = sql.sql("SELECT file_id FROM message_attachments WHERE message_id=?")
                .param(old.messageId()).query(Long.class).single();
        assertThat(legacy.playback(peer,conversation,old.messageId()).resource().getContentAsByteArray()).isEqualTo(audio);
        assertThat(send(api("/files/" + oldId + "/content", sessions.create(peer).accessToken())).body()).isEqualTo(audio);
        var body = new ByteArrayOutputStream();
        body.write(("--part\r\nContent-Disposition: form-data; name=\"kind\"\r\n\r\nVOICE\r\n"
                + "--part\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.m4a\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes());
        body.write(audio);
        body.write("\r\n--part--\r\n".getBytes());
        var upload = send(api("/files", token).header("Content-Type", "multipart/form-data; boundary=part")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())));
        assertThat(upload.statusCode()).as(new String(upload.body())).isEqualTo(201);
        var file = json.readTree(upload.body());
        assertThat(file.get("durationMs").asInt()).isBetween(950, 1100);
        String path = "/files/" + file.get("fileId").asString();
        assertThat(send(api(path, token)).statusCode()).isEqualTo(200);
        String stranger = sessions.create(user()).accessToken();
        for (String suffix : List.of("", "/thumbnail", "/content")) {
            assertThat(send(api(path + suffix, stranger)).statusCode()).isEqualTo(404);
        }
        var full = send(api(path + "/content", token));
        assertThat(full.statusCode()).isEqualTo(200);
        assertThat(full.body()).isEqualTo(audio);
        var partial = send(api(path + "/content", token).header("Range", "bytes=4-21"));
        assertThat(partial.statusCode()).isEqualTo(206);
        assertThat(partial.headers().firstValue("Content-Range")).contains("bytes 4-21/" + audio.length);
        assertThat(partial.body()).isEqualTo(Arrays.copyOfRange(audio, 4, 22));
        var bad = send(api(path + "/content", token).header("Range", "bytes=" + audio.length + "-"));
        assertThat(bad.statusCode()).isEqualTo(416);
        assertThat(json.readTree(bad.body()).at("/error/code").asString()).isEqualTo("RANGE_NOT_SATISFIABLE");
        assertThat(send(api(path, token).DELETE()).statusCode()).isEqualTo(204);
        assertThat(send(api(path, token)).statusCode()).isEqualTo(404);
        var second = send(api("/files", token).header("Content-Type", "multipart/form-data; boundary=part")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())));
        String newId = json.readTree(second.body()).path("fileId").asString();
        var message = new ChatMessageDto.Send(UUID.randomUUID(), ChatMessageDto.Type.VOICE, null, null, List.of(newId));
        var request = api("/conversations/" + conversation + "/messages", token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(message)));
        var created = send(request);
        assertThat(created.statusCode()).as(new String(created.body())).isEqualTo(201);
        var replay = send(request);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(json.readTree(created.body()).get("messageId")).isEqualTo(json.readTree(replay.body()).get("messageId"));
        String peerToken = sessions.create(peer).accessToken();
        var playable = send(api("/files/" + newId + "/content", peerToken).header("Range", "bytes=0-"));
        assertThat(playable.statusCode()).isEqualTo(206);
        assertThat(playable.body()).isEqualTo(audio);
        var page = gallery.list(peer, conversation, AttachmentDto.Kind.VOICE, null, 1);
        assertThat(page.items().getFirst().attachment().fileId()).isEqualTo(newId);
        assertThat(gallery.list(peer, conversation, AttachmentDto.Kind.VOICE, page.nextCursor(), 1)
                .items().getFirst().attachment().fileId()).isEqualTo(Long.toString(oldId));
        assertThatThrownBy(() -> gallery.list(peer, conversation, AttachmentDto.Kind.FILE, page.nextCursor(), 1))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void refreshAndRevokeLiveSocket() throws Exception {
        var pair = sessions.create(user());
        var frames = new LinkedBlockingQueue<String>();
        var closed = new CompletableFuture<Integer>();
        var socket = client.newWebSocketBuilder().header("Authorization", "Bearer " + pair.accessToken())
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws"), new WebSocket.Listener() {
                    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                        frames.add(data.toString());
                        ws.request(1);
                        return null;
                    }
                    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
                        closed.complete(code);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
        var next = sessions.refresh(pair.refreshToken());
        socket.sendText(json.writeValueAsString(Map.of("type", "auth.refresh",
                "data", Map.of("accessToken", next.accessToken()))), true).join();
        String body = frames.poll(5, TimeUnit.SECONDS);
        assertThat(body).isNotNull();
        assertThat(json.readTree(body).path("type").asString()).isEqualTo("auth.refreshed");
        sessions.logout(next.refreshToken());
        assertThat(closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
    }
    @Autowired DirectVoiceService legacy;
    @Autowired LocalFileStorage storage;
    @Autowired com.example.chatapp.auth.repository.UserDeviceRepository registrations;

    @Test
    void unregisteredCleanupOnlyMatchesTheCurrentCaseSensitiveToken() {
        var login = device(user());
        String id = UUID.randomUUID().toString();
        String token = "Test-" + id;
        sql.sql("INSERT INTO user_devices(device_id,user_id,session_id,platform,fcm_token) VALUES (?,?,?,'ANDROID',?)")
                .params(id, login.userId(), login.sessionId().toString(), token).update();
        assertThat(registrations.deleteUnregisteredToken("test-" + id)).isZero();
        assertThat(registrations.deleteUnregisteredToken(token)).isOne();
        assertThat(registrations.deleteUnregisteredToken(token)).isZero();
    }

    @Test
    void pendingBytesAreRemovedAfterManualAndScheduledDeletion() {
        long owner = user();
        for (boolean expired : List.of(false, true)) {
            var file = media.upload(owner, new MockMultipartFile("file", "note.txt", "text/plain",
                    "hello".getBytes()), null, null);
            long id = Long.parseLong(file.fileId());
            var path = storage.resolve(media.readable(owner, id).getStorageKey());
            assertThat(path).exists();
            if (expired) {
                sql.sql("UPDATE files SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id=?").param(id).update();
                media.cleanExpired();
            } else {
                media.delete(owner, id);
            }
            assertThat(path).doesNotExist();
            assertThat(sql.sql("SELECT COUNT(*) FROM files WHERE id=?").param(id).query(Long.class).single()).isZero();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MEDIA_TOOLS_TEST", matches = "true")
    void thumbnailAvatarAndSafeCleanup(@TempDir Path temp) throws Exception {
        long owner = user();
        String token = sessions.create(owner).accessToken();
        String viewer = sessions.create(user()).accessToken();
        Path webp = temp.resolve("a.webp");
        generateMedia(webp, "color=red:s=640x360", "-frames:v", "1");
        var file = media.upload(owner, new MockMultipartFile("file","x.jpg","image/jpeg", Files.readAllBytes(webp)), null, null);
        assertThat(file.mimeType()).isEqualTo("image/webp");
        String path = "/files/" + file.fileId();
        long id = Long.parseLong(file.fileId());
        for (int i = 0; i < 100 && media.readable(owner,id).getThumbnailKey() == null; i++) Thread.sleep(100);
        var thumb = send(api(path + "/thumbnail", token));
        assertThat(thumb.statusCode()).isEqualTo(200);
        var image = ImageIO.read(new java.io.ByteArrayInputStream(thumb.body()));
        assertThat(image.getWidth()).isEqualTo(320);
        assertThat(image.getHeight()).isEqualTo(180);
        String oldThumbnail = media.readable(owner, id).getThumbnailKey();
        sql.sql("UPDATE files SET thumbnail_key=NULL,created_at=UTC_TIMESTAMP(3)-INTERVAL 3 MINUTE WHERE id=?")
                .param(id).update();
        storage.deleteIfExists(oldThumbnail);
        media.recoverThumbnails();
        for (int i = 0; i < 100 && media.readable(owner,id).getThumbnailKey() == null; i++) Thread.sleep(100);
        assertThat(send(api(path + "/thumbnail", token)).statusCode()).isEqualTo(200);
        assertThat(send(api(path + "/thumbnail", viewer)).statusCode()).isEqualTo(404);
        var update = send(api("/users/me/avatar",token).header("Content-Type","application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"fileId\":\"" + id + "\"}")));
        assertThat(update.statusCode()).isBetween(200,204);
        assertThat(send(api(path + "/thumbnail",viewer)).statusCode()).isEqualTo(200);
        var originalPath = storage.resolve(media.readable(owner,id).getStorageKey());
        var thumbnailPath = storage.resolve(media.readable(owner,id).getThumbnailKey());
        assertThat(send(api("/users/me/avatar",token).DELETE()).statusCode()).isEqualTo(204);
        assertThat(originalPath).doesNotExist();
        assertThat(thumbnailPath).doesNotExist();
        assertThat(send(api(path + "/thumbnail",viewer)).statusCode()).isEqualTo(404);
        var pending = media.upload(owner, new MockMultipartFile("file","cleanup.txt","text/plain","test".getBytes()), null, null);
        long pendingId = Long.parseLong(pending.fileId());
        var bytes = storage.resolve(media.readable(owner,pendingId).getStorageKey());
        sql.sql("UPDATE files SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id IN (?,?)").params(id,pendingId).update();
        media.cleanExpired();
        assertThat(bytes).doesNotExist();
        assertThat(sql.sql("SELECT COUNT(*) FROM files WHERE id IN (?,?)").params(id,pendingId).query(Long.class).single()).isZero();
    }

    @Test
    void busyTimeoutAndDisconnect() throws Exception {
        var a = device(user());
        var b = device(user());
        var d = device(user());
        sql.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?),(?,?)").params(a.userId(),b.userId(),b.userId(),d.userId()).update();
        assertThat(race(() -> calls.create(a,b.userId(),UUID.randomUUID()), () -> calls.create(d,b.userId(),UUID.randomUUID()))).isOne();
        long id = sql.sql("SELECT call_id FROM active_calls WHERE user_id=?").param(b.userId()).query(Long.class).single();
        sql.sql("UPDATE calls SET ring_expires_at=UTC_TIMESTAMP(3) WHERE id=?").param(id).update();
        calls.deadlines();
        assertThat(calls.detail(b.userId(),id).status()).isEqualTo("MISSED");
        var next = calls.create(a, b.userId(), UUID.randomUUID()).call();
        calls.change(b, next.id(), CallService.Action.ACCEPT);
        sql.sql("UPDATE calls SET setup_deadline_at=UTC_TIMESTAMP(3) WHERE id=?").param(next.id()).update();
        assertThat(calls.detail(b.userId(),next.id()).endReason()).isEqualTo("CONNECTION_FAILED");
        var last = calls.create(a, b.userId(), UUID.randomUUID()).call();
        calls.change(b, last.id(), CallService.Action.ACCEPT);
        sql.sql("UPDATE calls SET control_lost_at=UTC_TIMESTAMP(3)-INTERVAL 31 SECOND WHERE id=?").param(last.id()).update();
        assertThat(calls.detail(a.userId(), last.id()).endReason()).isEqualTo("DISCONNECTED");
    }
    private final class Device implements WebSocket.Listener, AutoCloseable {
        final String token;
        final WebSocket socket;
        final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();

        Device(String token) throws Exception {
            this(token, "/ws");
        }

        Device(String token, String path) throws Exception {
            this.token = token;
            socket = client.newWebSocketBuilder().header("Authorization", "Bearer " + token)
                    .buildAsync(URI.create("ws://127.0.0.1:" + port + path), this)
                    .get(10, TimeUnit.SECONDS);
        }

        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            frames.add(data.toString());
            ws.request(1);
            return null;
        }

        JsonNode receive(String type) throws Exception {
            String frame = frames.poll(5, TimeUnit.SECONDS);
            assertThat(frame).as(type).isNotNull();
            var envelope = json.readTree(frame);
            assertThat(envelope.path("type").asString()).isEqualTo(type);
            assertThat(envelope.path("eventId").asString()).isNotBlank();
            return envelope.path("data");
        }

        void offer(String id) {
            socket.sendText(json.writeValueAsString(Map.of("type", "call.offer",
                    "data", Map.of("callId", id, "sdp", "v=0", "userId", "999"))), true).join();
        }

        public void close() {
            socket.sendClose(1000, "").join();
        }
    }

    @Test
    void httpCallAndSessionScopedSignaling() throws Exception {
        long a = user(), b = user();
        sql.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?)").params(a,b).update();
        try (var caller = new Device(sessions.create(a).accessToken());
             var receiver = new Device(sessions.create(b).accessToken());
             var other = new Device(sessions.create(b).accessToken())) {
            var payload = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                    Map.of("calleeId", Long.toString(b), "clientCallId", UUID.randomUUID().toString())));
            var post = api("/calls", caller.token).header("Content-Type","application/json").POST(payload);
            var response = send(post);
            assertThat(response.statusCode()).isEqualTo(201);
            String id = json.readTree(response.body()).path("callId").asString();
            assertThat(receiver.receive("call.incoming").path("callId").asString()).isEqualTo(id);
            other.receive("call.incoming");
            assertThat(send(post).statusCode()).isEqualTo(200);
            var empty = HttpRequest.BodyPublishers.noBody();
            assertThat(send(api("/calls/" + id + "/accept",receiver.token).POST(empty)).statusCode()).isEqualTo(200);
            assertThat(send(api("/calls/" + id + "/accept",other.token).POST(empty)).statusCode()).isEqualTo(409);
            caller.receive("call.accepted");
            receiver.receive("call.accepted");
            other.receive("call.accepted");
            caller.offer(id);
            var offer = receiver.receive("call.offer");
            assertThat(offer.path("sdp").asString()).isEqualTo("v=0");
            assertThat(offer.has("userId")).isFalse();
            assertThat(send(api("/calls/" + id + "/end",caller.token).POST(empty)).statusCode()).isEqualTo(200);
            assertThat(other.receive("call.ended").path("reason").asString()).isEqualTo("HANGUP");
        }
    }

    @Test
    void selectedSessionsExchangeSignalsAcrossBothSocketProtocols() throws Exception {
        long a = user(), b = user();
        sql.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?)").params(a,b).update();
        try (var caller = new Device(sessions.create(a).accessToken());
             var receiver = new Device(sessions.create(b).accessToken(), "/api/v1/direct-chat/events")) {
            var call = calls.create(sessions.verify(caller.token), b, UUID.randomUUID()).call();
            receiver.receive("DIRECT_CALL_CHANGED");
            calls.change(sessions.verify(receiver.token), call.id(), CallService.Action.ACCEPT);
            caller.receive("call.accepted");
            receiver.receive("DIRECT_CALL_CHANGED");
            String id = Long.toString(call.id());
            assertThat(calls.detail(a, call.id()).controlLostAt()).isNull();
            caller.offer(id);
            var offer = receiver.receive("DIRECT_CALL_SIGNAL");
            assertThat(offer.path("kind").asString()).isEqualTo("OFFER");
            assertThat(offer.path("payload").asString()).isEqualTo("v=0");
            receiver.socket.sendText(json.writeValueAsString(Map.of("callId", call.id(),
                    "kind", "ANSWER", "payload", "answer")), true).join();
            assertThat(caller.receive("call.answer").path("sdp").asString()).isEqualTo("answer");
            String candidate = json.writeValueAsString(Map.of("mid", "audio", "line", 0, "candidate", "ice"));
            receiver.socket.sendText(json.writeValueAsString(Map.of("callId", call.id(),
                    "kind", "ICE", "payload", candidate)), true).join();
            var ice = caller.receive("call.ice-candidate");
            assertThat(ice.path("sdpMid").asString()).isEqualTo("audio");
            assertThat(ice.path("sdpMLineIndex").asInt()).isZero();
            calls.change(sessions.verify(caller.token), call.id(), CallService.Action.END);
        }
    }

    @Autowired com.example.chatapp.chat.repository.MessageSendRepository sending;

    @Test
    void pushRecipientsMustStillBeMembersWithActiveSessions() {
        long owner = user(), peer = user(), outsider = user();
        long group = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','push',?)", owner);
        sql.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(group, owner, group, peer).update();
        var session = sessions.create(peer);
        for (var person : List.of(sessions.verify(session.accessToken()), device(outsider))) {
            sql.sql("INSERT INTO user_devices(device_id,user_id,session_id,platform,fcm_token) VALUES (?,?,?,'ANDROID',?)")
                    .params(UUID.randomUUID().toString(), person.userId(), person.sessionId().toString(),
                            "test-" + person.userId()).update();
        }
        assertThat(sending.activeDevices(group, List.of(peer, outsider))).containsExactly("test-" + peer);
        sql.sql("UPDATE conversation_members SET left_at=UTC_TIMESTAMP(3),left_reason='LEFT' WHERE conversation_id=? AND user_id=?")
                .params(group, peer).update();
        assertThat(sending.activeDevices(group, List.of(peer))).isEmpty();
        sql.sql("UPDATE conversation_members SET left_at=NULL,left_reason=NULL WHERE conversation_id=? AND user_id=?")
                .params(group, peer).update();
        sessions.logout(session.refreshToken());
        assertThat(sending.activeDevices(group, List.of(peer))).isEmpty();
    }

    @Test
    void translationQuotaCoversAllMessageIdsAndIsSeparateFromCalls() throws Exception {
        String token = sessions.create(user()).accessToken();
        for (int i = 1; i <= 21; i++) {
            var request = api("/messages/" + i + "/translations", token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"));
            var result = send(request);
            assertThat(result.statusCode()).isEqualTo(i == 21 ? 429 : 400);
            if (i == 21) assertThat(result.headers().firstValue("Retry-After")).isPresent();
        }
        assertThat(send(api("/calls", token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))).statusCode()).isEqualTo(400);
    }

    @Test
    void closedGroupRejectsFormerMemberButDoesNotDiscloseExistenceToOutsiders() {
        long owner = user(), outsider = user();
        long group = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','closed',?)", owner);
        sql.sql("INSERT INTO conversation_members(conversation_id,user_id,role) VALUES (?,?,'OWNER')")
                .params(group, owner).update();
        sql.sql("UPDATE conversation_members SET left_at=UTC_TIMESTAMP(3),left_reason='LEFT' WHERE conversation_id=?")
                .param(group).update();
        sql.sql("UPDATE conversations SET status='CLOSED' WHERE id=?").param(group).update();
        var text = new ChatMessageDto.Send(UUID.randomUUID(), ChatMessageDto.Type.TEXT, "text", null, List.of());
        assertThatThrownBy(() -> messages.send(owner, group, text))
                .isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("code", "GROUP_CLOSED");
        assertThatThrownBy(() -> messages.send(outsider, group, text))
                .isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("code", "NOT_FOUND");
    }

    @Test
    void authLimitsAndErrorEnvelope() throws Exception {
        var anon = client.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/v1/files/1")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(anon.statusCode()).isEqualTo(401);
        assertThat(anon.headers().firstValue("X-Request-Id")).isPresent();
        var token = sessions.create(user()).accessToken();
        var bad = api("/calls", token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"));
        for (int i = 0; i < 10; i++) assertThat(send(bad).statusCode()).isEqualTo(400);
        var limited = send(bad);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(json.readTree(limited.body()).at("/error/code").asString()).isEqualTo("RATE_LIMITED");
    }
    @Test
    @EnabledIfEnvironmentVariable(named = "MEDIA_TOOLS_TEST", matches = "true")
    void realOggAndMp4StayInOriginalFormat(@TempDir Path temp) throws Exception {
        long owner = user();
        Path ogg = temp.resolve("a.ogg");
        generateMedia(ogg, "sine=duration=1", "-c:a", "libopus");
        var voice = media.upload(owner, new MockMultipartFile("file","a.mp4","video/mp4",Files.readAllBytes(ogg)),
                MediaFile.Kind.VOICE, 200000L);
        assertThat(voice.durationMs()).isBetween(950L,1100L);
        assertThat(voice.mimeType()).isEqualTo("audio/ogg");
        Path mp4 = temp.resolve("a.mp4");
        generateMedia(mp4, "color=blue:s=320x640:d=1", "-c:v", "mpeg4");
        var video = media.upload(owner, new MockMultipartFile("file","a.txt","text/plain",Files.readAllBytes(mp4)), null, null);
        assertThat(video.mimeType()).isEqualTo("video/mp4");
        long id = Long.parseLong(video.fileId());
        for (int i = 0; i < 100 && media.readable(owner,id).getThumbnailKey() == null; i++) Thread.sleep(100);
        var row = media.readable(owner,id);
        assertThat(Files.mismatch(mp4,storage.resolve(row.getStorageKey()))).isEqualTo(-1);
        var thumb = ImageIO.read(storage.resolve(row.getThumbnailKey()).toFile());
        assertThat(thumb.getHeight()).isEqualTo(320);
        assertThat(thumb.getWidth()).isEqualTo(160);
        media.delete(owner,id);
        assertThat(storage.resolve(row.getThumbnailKey())).doesNotExist();
        media.delete(owner,Long.parseLong(voice.fileId()));
    }

    private static void generateMedia(Path output, String source, String option, String value) throws Exception {
        // Never read Maven's input pipe while generating a test fixture.
        var encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                source, option, value, output.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            assertThat(encoder.waitFor(20, TimeUnit.SECONDS)).as("Generating %s", output).isTrue();
            assertThat(encoder.exitValue()).isZero();
        } finally {
            if (encoder.isAlive()) encoder.destroyForcibly();
        }
    }

    private long insert(String query, Object... args) {
        var keys = new GeneratedKeyHolder();
        sql.sql(query).params(args).update(keys);
        return keys.getKey().longValue();
    }

    private long user() {
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?,'test','Test','ACTIVE')
                """, "+84" + String.format("%010d", ThreadLocalRandom.current().nextLong(10000000000L)),
                UUID.randomUUID() + "@example.org");
    }

    private CurrentUser device(long user) {
        return sessions.verify(sessions.create(user).accessToken());
    }

    private static int race(Callable<?> first, Callable<?> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new CyclicBarrier(2);
            var tasks = List.of(first, second).stream().map(task -> executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    task.call();
                    return 1;
                } catch (ApiException e) {
                    assertThat(e.getStatus().value()).isEqualTo(409);
                    return 0;
                }
            })).toList();
            return tasks.getFirst().get() + tasks.getLast().get();
        }
    }

    @Test
    void atomicAcceptReplayAndMedia() throws Exception {
        var a = device(user());
        var b = device(user());
        var other = device(b.userId());
        UUID key = UUID.randomUUID();
        assertThatThrownBy(() -> calls.create(a, b.userId(), key)).isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code", "FORBIDDEN");
        sql.sql("INSERT INTO friendships(user_low,user_high) VALUES (?,?)").params(a.userId(),b.userId()).update();
        var c = calls.create(a, b.userId(), key).call();
        assertThat(calls.create(a, b.userId(), key).created()).isFalse();
        assertThat(race(() -> calls.change(b, c.id(), CallService.Action.ACCEPT),
                () -> calls.change(other, c.id(), CallService.Action.ACCEPT))).isOne();
        var accepted = calls.detail(a.userId(), c.id());
        var data = json.createObjectNode().put("callId", Long.toString(c.id())).put("state", "CONNECTED");
        events.publishEvent(new SocketRegistry.Signal(a, "call.media-state", data));
        events.publishEvent(new SocketRegistry.Signal(accepted.selected(b) ? other : b, "call.media-state", data));
        assertThat(calls.detail(a.userId(), c.id()).status()).isEqualTo("ACCEPTED");
        events.publishEvent(new SocketRegistry.Signal(accepted.callee(), "call.media-state", data));
        assertThat(calls.detail(a.userId(), c.id()).status()).isEqualTo("CONNECTED");
        calls.change(a, c.id(), CallService.Action.END);
        assertThat(calls.create(a, b.userId(), key).call().status()).isEqualTo("ENDED");
        assertThat(sql.sql("SELECT COUNT(*) FROM active_calls WHERE call_id=?").param(c.id()).query(Long.class).single()).isZero();
    }

    @Test
    void attachRollbackReplayAndPermissions() throws Exception {
        long a = user(), b = user();
        long conversation = insert("INSERT INTO conversations(type,created_by) VALUES ('DIRECT',?)", a);
        sql.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(conversation,a,conversation,b).update();
        sql.sql("INSERT INTO direct_conversations(conversation_id,user_low,user_high) VALUES (?,?,?)")
                .params(conversation,a,b).update();
        var file = media.upload(a, new MockMultipartFile("file", "a.txt", "image/jpeg", "hello".getBytes()),
                null, null);
        long id = Long.parseLong(file.fileId());
        assertThat(file.mimeType()).isEqualTo("text/plain");
        assertThatThrownBy(() -> media.readable(b, id)).isInstanceOf(ApiException.class);
        var send = new ChatMessageDto.Send(UUID.randomUUID(), ChatMessageDto.Type.FILE, null, null, List.of(file.fileId()));
        var other = new ChatMessageDto.Send(UUID.randomUUID(), send.type(), null, null, send.attachmentIds());
        try (var device = new Device(sessions.create(b).accessToken())) {
            tx.executeWithoutResult(status -> {
                messages.send(a, conversation, send);
                status.setRollbackOnly();
            });
            assertThat(media.readable(a, id).getStatus()).isEqualTo(MediaFile.Status.PENDING);
            assertThat(device.frames.poll(200, TimeUnit.MILLISECONDS)).isNull();
            assertThat(race(() -> messages.send(a, conversation, send), () -> messages.send(a, conversation, other))).isOne();
            var delivered = device.receive("message.created");
            assertThat(delivered.at("/attachments/0/fileId").asString()).isEqualTo(file.fileId());
            assertThat(device.receive("conversation.updated").path("conversationId").asString())
                    .isEqualTo(Long.toString(conversation));
        }
        String won = sql.sql("SELECT client_message_id FROM messages WHERE conversation_id=?")
                .param(conversation).query(String.class).single();
        assertThat(messages.send(a, conversation, won.equals(send.clientMessageId().toString()) ? send : other).created()).isFalse();
        assertThat(media.readable(b, id).getStatus()).isEqualTo(MediaFile.Status.ATTACHED);
        assertThat(gallery.list(b, conversation, file.kind(), null, 20).items()).hasSize(1);
        assertThatThrownBy(() -> media.delete(a, id)).isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code", "CONFLICT");
        sql.sql("UPDATE conversation_members SET left_at=UTC_TIMESTAMP(3),left_reason='LEFT' WHERE conversation_id=? AND user_id=?")
                .params(conversation,b).update();
        assertThatThrownBy(() -> media.readable(b, id)).isInstanceOf(ApiException.class);
    }
}
