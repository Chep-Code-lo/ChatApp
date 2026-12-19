package com.example.chatapp.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class CallSignalPolicyTest {
    @Test
    public void callerReceivesOnlyOneAnswer() {
        CallSignalPolicy policy = new CallSignalPolicy(true);
        assertFalse(policy.accept("OFFER", "offer"));
        assertTrue(policy.accept("ANSWER", "answer"));
        assertFalse(policy.accept("ANSWER", "duplicate"));
    }

    @Test
    public void calleeAcceptsIceBeforeAndAfterOffer() {
        CallSignalPolicy policy = new CallSignalPolicy(false);
        assertTrue(policy.accept("ICE", "first"));
        assertFalse(policy.accept("ANSWER", "wrong"));
        assertTrue(policy.accept("OFFER", "offer"));
        assertFalse(policy.accept("OFFER", "duplicate"));
        assertTrue(policy.accept("ICE", "second"));
    }

    @Test
    public void missingOrOversizedPayloadDoesNotConsumeOffer() {
        CallSignalPolicy policy = new CallSignalPolicy(false);
        assertFalse(policy.accept("OFFER", null));
        assertFalse(policy.accept("OFFER", "  "));
        assertFalse(policy.accept("OFFER", "x".repeat(20001)));
        assertFalse(policy.accept("UNKNOWN", "x"));
        assertTrue(policy.accept("OFFER", "x".repeat(20000)));
    }
}
