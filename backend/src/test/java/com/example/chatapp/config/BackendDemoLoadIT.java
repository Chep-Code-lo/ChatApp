package com.example.chatapp.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.realtime.SocketRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Opt-in local demo only. Requires a fresh chat_load_test schema with no users or conversations. */
@EnabledIfEnvironmentVariable(named = "CHAT_LOAD_TEST_DB_URL",
        matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/chat_load_test[?]connectionTimeZone=UTC")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spring.datasource.url=${CHAT_LOAD_TEST_DB_URL}",
        "FCM_SERVICE_ACCOUNT=", "TRANSLATION_URL=", "otp.smtp.host=false",
        "SESSION_JWT_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="})
class BackendDemoLoadIT {
    private static final int USERS = 500;
    private static final int READS_PER_SECOND = 50;
    private static final int SECONDS = 30;
    @Autowired JdbcClient db;
    @Autowired SessionService sessions;
    @Autowired SocketRegistry registry;
    @Autowired JsonMapper json;
    @Value("${local.server.port}") int port;

    private record Sample(String route, int status, long micros, boolean valid) {}

    private List<String> fixture() {
        assertThat(db.sql("SELECT COUNT(*) FROM users").query(Long.class).single()).isZero();
        assertThat(db.sql("SELECT COUNT(*) FROM conversations").query(Long.class).single()).isZero();
        db.sql("""
                INSERT INTO users(id,display_name,phone_number,email,password_hash,status)
                WITH RECURSIVE numbers(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM numbers WHERE n<500)
                SELECT n,CONCAT('Demo ',n),CONCAT('+849',LPAD(n,8,'0')),CONCAT(n,'@example.invalid'),'fixture','ACTIVE'
                FROM numbers
                """).update();
        db.sql("INSERT INTO conversations(id,type,title,created_by) VALUES (1,'GROUP','A',1),(2,'GROUP','B',251)").update();
        db.sql("""
                INSERT INTO conversation_members(conversation_id,user_id,role)
                SELECT IF(id<=250,1,2),id,IF(id IN (1,251),'OWNER','MEMBER') FROM users
                """).update();
        db.sql("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text)
                SELECT conversation_id,user_id,UUID(),CONCAT('Sample ',user_id)
                FROM conversation_members WHERE user_id<=30 OR user_id BETWEEN 251 AND 280
                """).update();
        db.sql("""
                UPDATE conversations c SET last_message_id=(
                    SELECT MAX(m.id) FROM messages m WHERE m.conversation_id=c.id)
                """).update();
        var tokens = new ArrayList<String>();
        for (long user = 1; user <= USERS; user++) tokens.add(sessions.create(user).accessToken());
        return tokens;
    }

    @Test
    void readWhileFiveHundredSocketsStayOpen() throws Exception {
        var tokens = fixture();
        var sockets = new ArrayList<WebSocket>();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            try {
                for (String token : tokens) {
                    var socket = client.newWebSocketBuilder().header("Authorization", "Bearer " + token)
                            .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws"), new WebSocket.Listener() {})
                            .get(10, TimeUnit.SECONDS);
                    sockets.add(socket);
                }
                for (int i = 0; i < 100 && registry.connectionCount() < USERS; i++) Thread.sleep(20);
                assertThat(registry.connectionCount()).isEqualTo(USERS);
                for (int i = 0; i < 30; i++) assertThat(read(client, tokens, i).join().valid()).isTrue();
                var work = new ArrayList<CompletableFuture<Sample>>();
                long start = System.nanoTime();
                for (int i = 0; i < READS_PER_SECOND * SECONDS; i++) {
                    long target = start + TimeUnit.SECONDS.toNanos(i) / READS_PER_SECOND;
                    while (System.nanoTime() < target) LockSupport.parkNanos(target - System.nanoTime());
                    work.add(read(client, tokens, i));
                }
                var samples = work.stream().map(CompletableFuture::join).toList();
                long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                long serverErrors = samples.stream().filter(sample -> sample.status() >= 500).count();
                System.out.printf("DEMO sockets=%d reads=%d elapsedMs=%d serverErrors=%d%n",
                        registry.connectionCount(), samples.size(), durationMs, serverErrors);
                for (String route : List.of("conversations", "messages")) {
                    long[] times = samples.stream().filter(sample -> route.equals(sample.route()))
                            .mapToLong(Sample::micros).sorted().toArray();
                    long p95 = times[(int) Math.ceil(times.length * 0.95) - 1];
                    System.out.printf("DEMO route=%s count=%d p95Micros=%d%n", route, times.length, p95);
                    assertThat(p95).as("demo p95 for %s", route).isLessThan(300_000);
                }
                assertThat(registry.connectionCount()).isEqualTo(USERS);
                assertThat(samples).allMatch(Sample::valid);
            } finally {
                sockets.forEach(WebSocket::abort);
            }
        }
    }

    private CompletableFuture<Sample> read(HttpClient client, List<String> tokens, int index) {
        int user = index % USERS;
        boolean history = (index + index / USERS) % 2 == 0;
        String route = history ? "messages" : "conversations";
        String suffix = history ? "/" + (user < 250 ? 1 : 2) + "/messages?limit=30" : "";
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/conversations" + suffix))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + tokens.get(user)).GET().build();
        long start = System.nanoTime();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).handle((response, error) -> {
            long micros = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start);
            if (error != null) return new Sample(route, 0, micros, false);
            boolean valid = response.statusCode() == 200
                    && json.readTree(response.body()).path("items").size() == (history ? 30 : 1);
            return new Sample(route, response.statusCode(), micros, valid);
        });
    }
}
