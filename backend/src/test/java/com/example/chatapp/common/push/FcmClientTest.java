package com.example.chatapp.common.push;

import static com.example.chatapp.common.push.FcmClient.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class FcmClientTest {
    private final FcmClient client = new FcmClient(JsonMapper.builder().build(), "",
            new PushProperties(3000, 4000, 5000, 2, 2, 4, 1, 2, 30, 3));

    @AfterEach void close() { client.close(); }

    @Test void onlyAnExplicitFcmUnregisteredResponseCanRemoveAToken() {
        String body = """
                {"error":{"details":[{"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError",
                    "errorCode":"UNREGISTERED"}]}}
                """;
        assertThat(client.classify(404, body, "").outcome()).isEqualTo(UNREGISTERED);
        assertThat(client.classify(404, "<html>not found", "").outcome()).isEqualTo(REJECTED);
        assertThat(client.classify(404, body.replace("FcmError", "Other"), "").outcome()).isEqualTo(REJECTED);
        assertThat(client.classify(400, body, "").outcome()).isEqualTo(INVALID);
        assertThat(client.classify(401, body.replace("UNREGISTERED", "THIRD_PARTY_AUTH_ERROR"), "").outcome())
                .isEqualTo(FORBIDDEN);
    }

    @Test void distinguishesAuthAndTransientErrorsAndRespectsQuotaDelay() {
        assertThat(client.classify(200, "{}", "").outcome()).isEqualTo(SENT);
        assertThat(client.classify(401, "", "").outcome()).isEqualTo(AUTH);
        assertThat(client.classify(403, "", "").outcome()).isEqualTo(FORBIDDEN);
        assertThat(client.classify(429, "", "2")).isEqualTo(new FcmClient.Result(QUOTA, 60));
        assertThat(client.classify(429, "", "120")).isEqualTo(new FcmClient.Result(QUOTA, 120));
        assertThat(client.classify(503, "Busy", "15")).isEqualTo(new FcmClient.Result(TRANSIENT, 15));
        assertThat(client.classify(500, "", "bad").retryable()).isTrue();
    }
}
