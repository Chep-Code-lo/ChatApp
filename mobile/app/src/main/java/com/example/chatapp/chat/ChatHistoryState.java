package com.example.chatapp.chat;

final class ChatHistoryState {
    enum SearchStep { FOUND, MORE, PAUSE, MISSING }
    private static final int SEARCH_PAGE_BATCH = 5;
    private long target;
    private int searched;
    private String before;
    private String syncCursor;
    private String continuation;
    private long newest;
    private long confirmedRead;
    private long peerId, peerRead;
    private long requestedRead;
    private long inFlight;

    private boolean detailNeeded = true;
    private int failures;

    void invalidateDetail() { detailNeeded = true; }

    boolean takeDetail(boolean older) {
        if (older || !detailNeeded) return false;
        detailNeeded = false;
        return true;
    }

    long syncFailed(boolean withDetail) {
        detailNeeded |= withDetail;
        failures = Math.min(6, failures + 1);
        return Math.min(30_000L, 1000L << (failures - 1));
    }

    boolean needsRetry() { return failures > 0; }

    void seek(long messageId) {
        target = Math.max(0, messageId);
        searched = 0;
    }

    long target() {
        return target;
    }

    boolean seekBefore() {
        return target != 0 && target <= newest;
    }

    SearchStep locate(boolean found, long oldest) {
        if (found) {
            target = 0;
            return SearchStep.FOUND;
        }
        // A result may have arrived while the conversation was behind the search screen.
        if (seekBefore() ? before == null || oldest <= target : continuation == null) {
            return SearchStep.MISSING;
        }
        if (++searched < SEARCH_PAGE_BATCH) return SearchStep.MORE;
        searched = 0;
        return SearchStep.PAUSE;
    }

    String before() {
        return before;
    }

    String after() {
        return continuation != null ? continuation : syncCursor;
    }

    // A search may interleave a before page with an unfinished reconnect.
    boolean hasContinuation() { return continuation != null; }

    boolean applyPage(boolean older, long pageNewest, String next, String sync) {
        if (older) {
            before = pageNewest == 0 || next == null || next.equals(before) ? null : next;
            return false;
        }
        failures = 0;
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

    void confirmRead(long marker) {
        confirmedRead = Math.max(confirmedRead, marker);
    }

    void setPeer(long id, long marker) {
        if (peerId != id) peerRead = 0;
        peerId = id;
        if (id > 0) peerRead = Math.max(peerRead, marker);
    }

    long peerRead() {
        return peerRead;
    }

    boolean readReceipt(long account, long reader, long marker) {
        if (reader == account) confirmRead(marker);
        if (reader <= 0 || reader != peerId || marker <= peerRead) return false;
        peerRead = marker;
        return true;
    }

    long beginRead(long visible) {
        if (target != 0 || visible <= 0) return 0;
        requestedRead = Math.max(requestedRead, Math.min(visible, newest));
        if (inFlight != 0 || requestedRead <= confirmedRead) {
            return 0;
        }
        inFlight = requestedRead;
        return inFlight;
    }

    void finishRead(boolean success) {
        if (success) {
            confirmRead(inFlight);
        }
        inFlight = 0;
    }
}
