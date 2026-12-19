package com.example.chatapp.group;

import java.time.Instant;

final class PendingRequest {
    enum Action { ACCEPT, REJECT, CANCEL }
    final boolean sent;
    final long requestId, peerId;
    final Instant createdAt;

    PendingRequest(long account, boolean sent, long requestId, long sender, long receiver,
                   String status, String createdAt) {
        if (requestId <= 0 || sender <= 0 || receiver <= 0 || sender == receiver
                || (sent ? sender : receiver) != account || !"PENDING".equals(status)) {
            throw new IllegalArgumentException("Invalid pending request");
        }
        this.sent = sent;
        this.requestId = requestId;
        this.peerId = sent ? receiver : sender;
        this.createdAt = Instant.parse(createdAt);
    }

    String path(Action action) {
        if (sent != (action == Action.CANCEL)) throw new IllegalArgumentException("Wrong direction");
        String root = "/friend-requests/" + requestId;
        switch (action) {
            case ACCEPT: return root + "/accept";
            case REJECT: return root + "/reject";
            default: return root;
        }
    }

    boolean matchesResponse(Action action, long account, long id, long sender, long receiver, String status) {
        return !sent && id == requestId && sender == peerId && receiver == account
                && ((action == Action.ACCEPT && "ACCEPTED".equals(status))
                || (action == Action.REJECT && "REJECTED".equals(status)));
    }
}
