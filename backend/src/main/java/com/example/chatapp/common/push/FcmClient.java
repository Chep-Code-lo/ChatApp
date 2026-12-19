package com.example.chatapp.common.push;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
public class FcmClient {
    private static final String AUTH = "https://oauth2.googleapis.com/token";
    private final JsonMapper json;
    private final String account;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private String bearer;
    private Instant renewAt = Instant.EPOCH;
    private URI endpoint;

    public FcmClient(JsonMapper json, @Value("${FCM_SERVICE_ACCOUNT:}") String account) {
        this.json = json;
        this.account = account;
    }

    public boolean enabled() {
        return !account.isBlank();
    }

    public void send(String device, Map<String, String> data, Map<String, String> android) throws Exception {
        String access = token();
        var message = Map.of("token", device, "android", android, "data", data);
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(4))
                .header("Authorization", "Bearer " + access).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("message", message))))
                .build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status / 100 != 2) log.warn("FCM rejected notification with HTTP {}", status);
    }

    private synchronized String token() throws Exception {
        Instant now = Instant.now();
        if (now.isBefore(renewAt)) return bearer;
        var config = json.readTree(Files.readAllBytes(Path.of(account)));
        String project = config.path("project_id").asString("");
        if (!project.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException();
        endpoint = URI.create("https://fcm.googleapis.com/v1/projects/" + project + "/messages:send");
        var pem = config.path("private_key").asString("").replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "");
        var key = KeyFactory.getInstance("RSA").generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem)));
        var claims = new JWTClaimsSet.Builder().issuer(config.path("client_email").asString(""))
                .claim("scope", "https://www.googleapis.com/auth/firebase.messaging").audience(AUTH)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(3600))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(key));
        var request = HttpRequest.newBuilder(URI.create(AUTH)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + jwt.serialize()))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IllegalStateException();
        var payload = json.readTree(response.body());
        bearer = payload.get("access_token").asString();
        renewAt = now.plusSeconds(Math.max(0, payload.path("expires_in").asInt(0) - 60));
        return bearer;
    }

    @PreDestroy
    void close() {
        http.shutdownNow();
    }
}
