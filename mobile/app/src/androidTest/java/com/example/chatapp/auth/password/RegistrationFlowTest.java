package com.example.chatapp.auth.password;

import com.example.chatapp.R;
import com.example.chatapp.auth.password.RegistrationFlow.Action;
import com.example.chatapp.auth.password.RegistrationFlow.Reply;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class RegistrationFlowTest {
    private static final String ID = "00000000-0000-4000-8000-000000000001";
    private static final String CREATED = "{\"challengeId\":\"" + ID + "\",\"purpose\":\"REGISTER\","
            + "\"expiresAt\":\"1970-01-01T00:05:01Z\",\"resendAfterSeconds\":45}";
    private final OtpChallenge challenge = OtpChallenge.issued(ID, "REGISTER", 1000);

    @Test public void forgotRejectsRegistrationAndResetRequires204() {
        assertNull(Reply.parse(Action.FORGOT, null, 202, CREATED, null, 1000).challenge);
        Reply accepted = Reply.parse(Action.FORGOT, null, 202,
                CREATED.replace("REGISTER", "RESET_PASSWORD"), null, 1000);
        assertEquals(OtpChallenge.Purpose.RESET_PASSWORD, accepted.challenge.purpose);
        assertEquals(ID, accepted.challenge.id);
        assertEquals(0, Reply.parse(Action.RESET, null, 204, "", null, 1000).message);
        assertNotEquals(0, Reply.parse(Action.RESET, null, 200, "", null, 1000).message);
    }

    @Test public void payloadsFollowServerDto() throws Exception {
        JSONObject request = Action.registration(" Demo ", " 0900000000 ", " demo@example.invalid ", " a1 abcde ");
        assertEquals(4, request.length());
        assertEquals("Demo", request.getString("displayName"));
        assertEquals("0900000000", request.getString("phoneNumber"));
        assertEquals("demo@example.invalid", request.getString("email"));
        assertEquals(" a1 abcde ", request.getString("password"));
        JSONObject verify = Action.VERIFY.payload(ID, "012345");
        assertEquals(2, verify.length());
        assertEquals("012345", verify.getString("code"));
        assertEquals(ID, verify.getString("challengeId"));
        assertEquals(1, Action.RESEND.payload(ID, null).length());
    }

    @Test public void usesServerExpiryAndCooldown() {
        Reply created = Reply.parse(Action.REGISTER, null, 201, CREATED, null, 1000);
        assertEquals(ID, created.challenge.id);
        assertEquals(301000, created.challenge.expiresAt);
        assertEquals(45, created.challenge.secondsLeft(1000));
    }

    @Test public void rejectsWrongPurposeMalformedAndExpiredChallenges() {
        for (String bad : new String[]{CREATED.replace("REGISTER", "RESET_PASSWORD"),
                CREATED.replace(ID, "bad"), CREATED.replace("45", "-1"), "{}", "<html>"}) {
            assertNull(Reply.parse(Action.REGISTER, null, 201, bad, null, 1000).challenge);
        }
        assertEquals(R.string.auth_otp_expired,
                Reply.parse(Action.REGISTER, null, 201, CREATED, null, 301000).message);
    }

    @Test public void verificationNeverTreatsResetAsRegistration() {
        assertEquals(0, Reply.parse(Action.VERIFY, challenge, 200, "", null, 1000).message);
        String token = "{\"resetToken\":\"fixture\"}";
        assertNotEquals(0, Reply.parse(Action.VERIFY, challenge, 200, token, null, 1000).message);
        OtpChallenge reset = OtpChallenge.issued(ID, "RESET_PASSWORD", 1000);
        assertEquals("fixture", Reply.parse(Action.VERIFY, reset, 200, token, null, 1000).resetToken);
        assertNotEquals(0, Reply.parse(Action.VERIFY, reset, 200, "", null, 1000).message);
    }

    @Test public void resendKeepsIdAndRenewsDeadline() {
        Reply sent = Reply.parse(Action.RESEND, challenge, 204, "", null, 62000);
        assertEquals(ID, sent.challenge.id);
        assertEquals(60, sent.challenge.secondsLeft(62000));
        assertEquals(362000, sent.challenge.expiresAt);
    }

    @Test public void distinguishesConflictLockWrongCodeAndRateLimit() {
        assertEquals(R.string.auth_register_conflict,
                Reply.parse(Action.REGISTER, null, 409, "", null, 1000).message);
        assertEquals(31000, Reply.parse(Action.RESEND, challenge, 429, "", "30", 1000).retryAt);
        assertEquals(R.string.auth_otp_locked, Reply.parse(Action.VERIFY, challenge, 429,
                "{\"error\":{\"code\":\"OTP_ATTEMPTS_EXCEEDED\"}}", null, 1000).message);
        assertEquals(R.string.auth_otp_wrong, Reply.parse(Action.VERIFY, challenge, 400,
                "{\"error\":{\"code\":\"OTP_INVALID\"}}", null, 1000).message);
    }
}
