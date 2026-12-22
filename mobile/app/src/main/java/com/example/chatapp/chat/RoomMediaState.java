package com.example.chatapp.chat;

import java.util.HashSet;
import java.util.Set;

/** Tracks WebRTC links independently of HTTP heartbeats. */
final class RoomMediaState {
    private final Set<Long> ready = new HashSet<>();
    private final Set<Long> failed = new HashSet<>();

    void connected(long peer) {
        failed.remove(peer);
        ready.add(peer);
    }

    // Permit one ICE restart per outage, even if several failure callbacks arrive.
    boolean failed(long peer) {
        ready.remove(peer);
        return failed.add(peer);
    }

    boolean connected() { return !ready.isEmpty(); }

    boolean lostAll() { return ready.isEmpty() && !failed.isEmpty(); }

    void remove(long peer) {
        ready.remove(peer);
        failed.remove(peer);
    }

    void clear() {
        ready.clear();
        failed.clear();
    }
}
