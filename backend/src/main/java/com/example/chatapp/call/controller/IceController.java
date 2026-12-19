package com.example.chatapp.call.controller;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IceController {
    private final String stun;
    private final String turn;
    private final String secret;

    public IceController(@Value("${STUN_URL:}") String stun, @Value("${TURN_URL:}") String turn,
                         @Value("${TURN_SECRET:}") String secret) {
        this.stun = stun;
        this.turn = turn;
        this.secret = secret;
    }

    @GetMapping("/api/v1/webrtc/ice-servers")
    public Map<String, Object> servers(@AuthenticationPrincipal CurrentUser user) throws GeneralSecurityException {
        var servers = new ArrayList<Map<String, Object>>();
        if (stun.matches("stuns?:.+")) servers.add(Map.of("urls", List.of(stun)));
        if (turn.matches("turns?:.+") && !secret.isBlank()) {
            String username = Instant.now().plusSeconds(600).getEpochSecond() + ":" + user.userId();
            Mac signer = Mac.getInstance("HmacSHA1");
            signer.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String credential = Base64.getEncoder().encodeToString(signer.doFinal(username.getBytes(StandardCharsets.UTF_8)));
            servers.add(Map.of("urls", List.of(turn), "username", username, "credential", credential));
        }
        if (servers.isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Chưa cấu hình ICE.");
        }
        return Map.of("iceServers", servers);
    }
}
