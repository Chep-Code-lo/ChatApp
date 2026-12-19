package com.example.chatapp.chat;

final class CallSignalPolicy {
    static final int MAX_PENDING = 128;
    private final boolean caller;
    private boolean descriptionReceived;

    CallSignalPolicy(boolean caller) {
        this.caller = caller;
    }

    static boolean valid(String kind, String payload) {
        return payload != null && payload.length() <= 20_000 && !payload.isBlank()
                && ("ICE".equals(kind) || "OFFER".equals(kind) || "ANSWER".equals(kind));
    }

    boolean accept(String kind, String payload) {
        if (!valid(kind, payload)) {
            return false;
        }
        if ("ICE".equals(kind)) {
            return true;
        }
        if (descriptionReceived || !(caller ? "ANSWER" : "OFFER").equals(kind)) {
            return false;
        }
        descriptionReceived = true;
        return true;
    }
}
