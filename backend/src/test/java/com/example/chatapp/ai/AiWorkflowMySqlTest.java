package com.example.chatapp.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.example.chatapp.ChatAppApplication;
import com.example.chatapp.auth.service.SessionService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Full HTTP, bearer authentication, actual MySQL projections, loopback-only fake provider. */
@EnabledIfEnvironmentVariable(named = "AI_TEST_DB_URL", matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/chat_app[?].+")
class AiWorkflowMySqlTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> output = new AtomicReference<>();
    private final AtomicReference<Runnable> during = new AtomicReference<>();
    private JdbcClient db;
    private String base;
    private HttpClient client;

    @Test
    void fullStackAndConcurrentRevocation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                calls.incrementAndGet();
                var change = during.getAndSet(null);
                if (change != null) change.run();
                byte[] body = json.writeValueAsBytes(Map.of("choices", List.of(Map.of("finish_reason", "stop",
                        "message", Map.of("content", output.get())))));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var app = new SpringApplication(ChatAppApplication.class);
        var properties = new HashMap<String,Object>();
        properties.put("spring.datasource.url", System.getenv("AI_TEST_DB_URL"));
        properties.put("spring.datasource.username", System.getenv("AI_TEST_DB_USER"));
        properties.put("spring.datasource.password", System.getenv().getOrDefault("AI_TEST_DB_PASSWORD", ""));
        properties.put("server.address", "127.0.0.1");
        properties.put("server.port", "0");
        properties.put("SESSION_JWT_KEY", randomKey());
        properties.put("OTP_HMAC_KEY", randomKey());
        properties.put("otp.smtp.host", "false");
        properties.put("TRANSLATION_URL", "");
        properties.put("FCM_SERVICE_ACCOUNT", "");
        properties.put("app.ai.enabled", true);
        properties.put("app.ai.api-key", "test-only");
        properties.put("app.ai.base-url", "http://127.0.0.1:" + server.getAddress().getPort());
        properties.put("app.ai.model", "local-fixture");
        properties.put("app.ai.rate-limit-per-minute", 60);
        app.addInitializers(ctx -> ctx.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("ai-integration", properties)));
        try (var http = HttpClient.newHttpClient(); var context = app.run()) {
            client = http;
            base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port") + "/api/v1/";
            db = context.getBean(JdbcClient.class);
            long me = user("An"), peer = user("Bình"), outsider = user("Cường");
            var sessions = context.getBean(SessionService.class);
            String mine = sessions.create(me).accessToken();
            String theirs = sessions.create(peer).accessToken();
            String other = sessions.create(outsider).accessToken();
            long chat = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','AI demo',?)",me);
            db.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                    .params(chat,me,chat,peer).update();
            long mid = insert("INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text) VALUES (?,?,UUID(),?)",
                    chat,peer,"Mình sẽ hoàn thành backend, deadline là 25/12.");
            db.sql("UPDATE conversations SET last_message_id=? WHERE id=?").params(mid,chat).update();
            db.sql("UPDATE conversation_members SET unread_count=1 WHERE conversation_id=? AND user_id=?")
                    .params(chat,me).update();
            String room = "conversations/" + chat, message = "messages/" + mid;
            String settings = "ai/settings";
            Map<String,Object> optIn = Map.of("enabled",true,"shareContent",true,"language","vi","expectedRevision",0);
            api(null,"GET",settings,null,401);
            var defaults = api(mine,"GET",settings,null,200);
            assertFalse(defaults.path("enabled").asBoolean());
            assertEquals(5, defaults.path("features").size());
            assertFalse(defaults.path("features").toString().contains("TRANSLATION"));
            api(mine,"POST","ai/rewrite",Map.of("text","Xin chào","mode","POLITE"),403);
            assertEquals("AI_CONSENT_REQUIRED", api(mine, "POST", room + "/ai/replies",
                    Map.of("messageId", mid), 403).path("error").path("code").asString());
            for (String token : List.of(mine,theirs,other)) api(token,"PUT",settings,optIn,200);
            api(other,"POST",room+"/ai/summary", Map.of(),403);
            api(other,"POST",message+"/ai/safety-check",Map.of(),403);
            api(mine,"POST","ai/rewrite",Map.of("mode","POLITE","text"," "),400);
            assertEquals(0,calls.get());

            output.set("{\"result\":\"Dạ chào bạn\"}");
            assertEquals("Dạ chào bạn", api(mine,"POST","ai/rewrite",Map.of("mode","POLITE","text","chào","targetLanguage","AUTO"),200)
                    .path("result").asString());
            output.set("""
                    {"suggestions":[{"text":"Cảm ơn bạn","tone":"FRIENDLY"},{"text":"Cần hỗ trợ gì không?","tone":"QUESTION"},
                     {"text":"Mình hiểu rồi","tone":"NEUTRAL"}]}
                    """);
            api(mine, "POST", room + "/ai/replies", Map.of(), 400);
            assertEquals(3,api(mine,"POST",room+"/ai/replies",Map.of("messageId",mid),200).path("suggestions").size());

            assertTrue(db.sql("SELECT COALESCE(SUM(tokens),0) FROM ai_daily_usage WHERE account_id=?")
                    .param(me).query(Long.class).single() > 0);
            assertTrue(db.sql("SELECT COALESCE(SUM(tokens),0) FROM ai_daily_usage WHERE account_id=0")
                    .query(Long.class).single() > 0);
            var detail = api(mine,"GET",room,null,200);
            assertEquals(1,detail.path("unreadCount").asInt());
            String boundary = detail.path("unreadToken").asString();
            api(mine,"PUT",room+"/read",Map.of("lastReadMessageId",mid),204);
            assertEquals(0,api(mine,"GET",room,null,200).path("unreadCount").asInt());
            output.set("""
                    {"overview":"Hạn là 25/12","keyPoints":[{"text":"Backend","messageIds":["m1"]}],
                    "actionItems":[{"text":"Hoàn thành backend","messageIds":["m1"],"assignee":"u1","deadline":"25/12"}],
                    "topics":[],"decisions":[],"openQuestions":[],"mentions":[]}
                    """);
            var summary = Map.of("scope","UNREAD","unreadToken",boundary);
            var result = api(mine,"POST",room+"/ai/summary",summary,200);
            assertEquals(1,result.path("messageCount").asInt());
            assertEquals(Long.toString(peer),result.path("actionItems").get(0).path("assigneeUserId").asString());
            int count = calls.get();
            assertTrue(api(mine,"POST",room+"/ai/summary",summary,200).path("cached").asBoolean());
            assertEquals(count,calls.get());
            if (Boolean.parseBoolean(System.getenv("AI_HTTP_BENCHMARK"))) {
                measureWarmSummary(mine, room + "/ai/summary", summary);
            }

            output.set("{\"answer\":\"Hạn là 25/12\",\"messageIds\":[\"m1\"]}");
            var question = Map.of("question","Deadline backend là ngày nào?");
            var answer = api(mine,"POST",room+"/ai/ask",question,200);
            assertEquals("LLM",answer.path("mode").asString());
            assertEquals(Long.toString(mid),answer.path("sources").get(0).path("messageId").asString());
            assertEquals("CACHE",api(mine,"POST",room+"/ai/ask",question,200).path("mode").asString());
            assertEquals("NOT_FOUND",api(mine,"POST",room+"/ai/ask",Map.of("question","weather London"),200)
                    .path("mode").asString());
            var focus = Map.of("question","Tin nhắn này nói gì?", "messageId",mid);
            assertEquals("LLM",api(mine,"POST",room+"/ai/ask",focus,200).path("mode").asString());
            api(other,"POST",room+"/ai/ask",focus,403);
            int beforeExclusions = calls.get();
            api(theirs, "PUT", settings, Map.of("enabled", true, "shareContent", false, "language", "vi", "expectedRevision", 1), 200);
            assertEquals("AI_CONTEXT_EMPTY", api(mine, "POST", room + "/ai/replies",
                    Map.of("messageId", mid), 422).path("error").path("code").asString());
            api(theirs, "PUT", settings, optIn, 409);
            api(theirs, "PUT", settings, Map.of("enabled",true,"shareContent",true,"language","vi","expectedRevision",2), 200);
            long voice = insert("INSERT INTO messages(conversation_id,sender_id,client_message_id,type) VALUES (?,?,UUID(),'VOICE')",
                    chat, peer);
            assertEquals("AI_CONTEXT_EMPTY", api(mine, "POST", room + "/ai/replies",
                    Map.of("messageId", voice), 422).path("error").path("code").asString());
            assertEquals("AI_ACCESS_DENIED", api(other, "POST", room + "/ai/replies",
                    Map.of("messageId", voice), 403).path("error").path("code").asString());
            assertEquals(beforeExclusions, calls.get());

            int beforeRemovedModes = calls.get();
            for (String mode : List.of("AI", "AUTO")) {
                api(mine,"POST",message+"/translations",Map.of("mode",mode,"targetLanguage","en"),400);
            }
            api(mine,"POST","ai/rewrite",Map.of("mode","TRANSLATE","text","Xin chào","targetLanguage","en"),400);
            assertEquals(beforeRemovedModes,calls.get());
            api(mine,"GET",message+"/translations?targetLanguage=en",null,404);
            output.set("{\"signals\":[]}");
            assertEquals("LOCAL",api(mine,"POST",message+"/ai/safety-check",Map.of(),200).path("analysisMode").asString());
            assertEquals("HYBRID",api(mine,"POST",message+"/ai/safety-check",Map.of("useAi",true),200)
                    .path("analysisMode").asString());

            output.set("{\"answer\":\"Không đúng\",\"messageIds\":[\"m999\"]}");
            api(mine,"POST",room+"/ai/ask",Map.of("question","Deadline backend?","refresh",true),502);
            output.set("{\"answer\":\"Hạn là 25/12\",\"messageIds\":[\"m1\"]}");
            during.set(() -> db.sql("UPDATE conversation_members SET left_at=UTC_TIMESTAMP(3),left_reason='LEFT' WHERE user_id=? AND conversation_id=?")
                    .params(me,chat).update());
            api(mine,"POST",room+"/ai/ask",Map.of("question","Deadline backend?","refresh",true),403);
            int before = calls.get();
            api(mine,"POST",room+"/ai/summary",summary,403);
            assertEquals(before,calls.get());
        } finally {
            server.stop(0);
        }
    }

    // Warm, authenticated end-to-end path. One bounded burst per level stays below the real request limit.
    private void measureWarmSummary(String token, String path, Map<String,String> body) throws Exception {
        int initial = calls.get();
        try (var executor = Executors.newFixedThreadPool(20)) {
            for (int concurrency : List.of(1, 5, 10, 20)) {
                var start = new CyclicBarrier(concurrency);
                List<Future<Long>> futures = new ArrayList<>();
                for (int i = 0; i < concurrency; i++) {
                    futures.add(executor.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        long before = System.nanoTime();
                        var result = api(token, "POST", path, body, 200);
                        long elapsed = System.nanoTime() - before;
                        assertTrue(result.path("cached").asBoolean());
                        assertEquals(1, result.path("messageCount").asInt());
                        return elapsed;
                    }));
                }
                var samples = new ArrayList<Long>();
                for (Future<Long> future : futures) samples.add(future.get(20, TimeUnit.SECONDS));
                Collections.sort(samples);
                assertEquals(initial, calls.get());
                System.out.printf(Locale.ROOT,
                        "AI_HTTP_SUMMARY n=%d p50Ms=%.3f p95Ms=%.3f cacheHits=%d extraProviderCalls=%d%n",
                        concurrency, samples.get((concurrency - 1) / 2) / 1e6,
                        samples.get((int) Math.ceil(concurrency * .95) - 1) / 1e6, concurrency, calls.get() - initial);
            }
        }
    }

    private static String randomKey() {
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private long user(String name) {
        return insert("INSERT INTO users(phone_number,email,password_hash,display_name,status) VALUES (?,?,'fixture',?,'ACTIVE')",
                "+" + ThreadLocalRandom.current().nextLong(100000000000L,999999999999L),
                UUID.randomUUID() + "@example.test",name);
    }

    private long insert(String sql, Object... parameters) {
        var keys = new GeneratedKeyHolder();
        db.sql(sql).params(parameters).update(keys,"id");
        return keys.getKey().longValue();
    }

    private JsonNode api(String token, String method, String path, Object data, int expected) throws Exception {
        var body = data == null ? HttpRequest.BodyPublishers.noBody() :
                HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(data));
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
                .header("Content-Type","application/json").method(method,body);
        if (token != null) builder.header("Authorization","Bearer " + token);
        var response = client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        JsonNode value = response.body().isEmpty() ? json.createObjectNode() : json.readTree(response.body());
        assertEquals(expected,response.statusCode(),() -> method + " " + path + " " + value.path("error").path("code"));
        return value;
    }
}
