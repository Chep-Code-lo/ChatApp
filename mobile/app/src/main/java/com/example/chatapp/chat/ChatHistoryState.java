package com.example.chatapp.chat;

final class ChatHistoryState {
    private String before;
    private String syncCursor;
    private String continuation;
    private long newest;
    private long confirmedRead;
    private long requestedRead;
    private long inFlight;

    String before() {
        return before;
    }

    String after() {
        return continuation != null ? continuation : syncCursor;
    }

    boolean applyPage(boolean older, long pageNewest, String next, String sync) {
        if (older) {
            before = pageNewest == 0 || next == null || next.equals(before) ? null : next;
            return false;
        }
        String previous = after();
        if (previous == null) {
            before = next;
        }
        continuation = null;
        if (pageNewest <= newest) {
            return false;
        }
        newest = pageNewest;
        if (sync != null) {
            syncCursor = sync;
        }
        if (previous != null && next != null && !next.equals(previous)) {
            continuation = next;
        }
        return continuation != null;
    }

    long beginRead(long visible) {
        requestedRead = Math.max(requestedRead, Math.min(visible, newest));
        if (inFlight != 0 || requestedRead <= confirmedRead) {
            return 0;
        }
        inFlight = requestedRead;
        return inFlight;
    }

    void finishRead(boolean success) {
        if (success) {
            confirmedRead = Math.max(confirmedRead, inFlight);
        }
        inFlight = 0;
    }
}
