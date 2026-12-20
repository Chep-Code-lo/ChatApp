package com.example.chatapp.chat;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One in-memory forwarding operation per conversation screen, including across rotation. */
public final class ChatForwardModel extends ViewModel {
    enum Phase { IDLE, LOADING, CHOOSING, LOAD_ERROR, SENDING, RETRY, REJECTED, SENT }

    final MutableLiveData<Phase> phase = new MutableLiveData<>(Phase.IDLE);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> selected = new LinkedHashSet<>();
    private ChatDirectoryQuery query;
    private Object owner;
    private long source;
    private String contactText;

    boolean contact() { return contactText != null; }

    void startContact(ChatActivity.Session session, long user, String name) {
        if (user <= 0 || query != null || !active(session)) return;
        contactText = ContactCard.encode(user, name);
        query = new ChatDirectoryQuery("");
        load(session);
    }
    private String requestId;
    private List<String> destinations;
    private long retryAt;
    int error;

    void bind(Object identity) {
        if (identity != owner) {
            clear();
            owner = identity;
        }
    }

    private boolean active(ChatActivity.Session session) {
        return session.identity == owner && session.isActive();
    }

    void start(ChatActivity.Session session, long messageId) {
        if (messageId <= 0 || query != null || !active(session)) return;
        source = messageId;
        query = new ChatDirectoryQuery("");
        load(session);
    }

    List<ConversationRow> rows() { return query.snapshot(); }
    boolean hasMore() { return query.hasMore(); }
    int count() { return selected.size(); }
    boolean checked(long id) { return selected.contains(Long.toString(id)); }

    boolean toggle(long id) {
        if (!choosing() || !query.containsConversation(id)) return false;
        String value = Long.toString(id);
        if (contact()) {
            selected.clear();
            return selected.add(value);
        }
        return selected.remove(value) || (selected.size() < 5 && selected.add(value));
    }

    boolean choosing() {
        return phase.getValue() == Phase.CHOOSING || phase.getValue() == Phase.LOAD_ERROR;
    }

    void load(ChatActivity.Session session) {
        if (!active(session) || query == null || (phase.getValue() != Phase.IDLE && !choosing())) return;
        ChatDirectoryQuery page = query;
        String cursor = page.cursor(Source.CONVERSATIONS, false);
        if (cursor == null && !page.snapshot().isEmpty()) return;
        phase.setValue(Phase.LOADING);
        worker.execute(() -> {
            try {
                if (!session.isActive() || page.cancelled()) return;
                var result = new ChatDirectoryPage(Source.CONVERSATIONS,
                        session.data.getConversations("", cursor, page::register), unused -> "");
                main.post(() -> {
                    if (query != page || !active(session)) return;
                    page.apply(Source.CONVERSATIONS, cursor == null, result.rows, result.next);
                    phase.setValue(Phase.CHOOSING);
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (query == page && active(session)) phase.setValue(Phase.LOAD_ERROR);
                });
            } finally {
                page.register(null);
            }
        });
    }

    long waitMillis() { return Math.max(0, retryAt - SystemClock.elapsedRealtime()); }

    void send(ChatActivity.Session session) {
        if (!active(session) || selected.isEmpty() || waitMillis() > 0
                || (!choosing() && phase.getValue() != Phase.RETRY)) return;
        // After an uncertain outcome the next attempt must replay the original UUID and order.
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            destinations = List.copyOf(selected);
        }
        String request = requestId;
        List<String> targets = destinations;
        long message = source;
        String card = contactText;
        phase.setValue(Phase.SENDING);
        worker.execute(() -> {
            try {
                if (!session.isActive()) return;
                if (card != null) {
                    long destination = Long.parseLong(targets.get(0));
                    JSONObject result = session.data.sendTextMessage(destination, request, card, null);
                    if (!ChatData.isTimelineMessage(result) || ChatData.id(result, "conversationId") != destination
                            || ChatData.id(result.optJSONObject("sender"), "userId") != session.user
                            || !request.equals(result.optString("clientMessageId"))) {
                        throw new JSONException("Unexpected contact receipt");
                    }
                } else {
                    JSONObject result = session.data.forward(message, request, targets);
                    validate(result, targets, session.user);
                }
                main.post(() -> {
                    if (request.equals(requestId) && active(session)) phase.setValue(Phase.SENT);
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (request.equals(requestId) && active(session)) failed(failure);
                });
            }
        });
    }

    static void validate(JSONObject page, List<String> targets, long account) throws JSONException {
        if (page == null || !page.isNull("nextCursor") || !Boolean.FALSE.equals(page.opt("hasMore"))) {
            throw new JSONException("Invalid forward receipt");
        }
        JSONArray items = page.getJSONArray("items");
        if (items.length() != targets.size()) throw new JSONException("Incomplete forward receipt");
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            long id = ChatData.id(item, "messageId");
            if (id <= 0 || !ids.add(id) || !targets.get(i).equals(item.opt("conversationId"))
                    || ChatData.id(item.getJSONObject("sender"), "userId") != account
                    || item.optJSONObject("forwardedFrom") == null) {
                throw new JSONException("Unexpected forwarded message");
            }
        }
    }

    private void failed(Exception failure) {
        int status = ChatActivity.httpStatus(failure);
        if (status == 0 || status == 408 || status == 429 || status >= 500) {
            retryAt = SystemClock.elapsedRealtime() + 1000L * ChatActivity.retryAfterSeconds(failure);
            error = status == 429 ? R.string.chat_forward_limit : R.string.chat_forward_retry;
            phase.setValue(Phase.RETRY);
            return;
        }
        if (status == 409) {
            error = "GROUP_CLOSED".equals(ChatActivity.apiErrorCode(failure))
                    ? R.string.group_members_closed : R.string.chat_forward_conflict;
        } else if (status == 401) error = R.string.chat_session_expired;
        else error = R.string.chat_forward_rejected;
        phase.setValue(Phase.REJECTED);
    }

    void clear() {
        if (query != null) query.cancel();
        query = null;
        contactText = null;
        selected.clear();
        requestId = null;
        destinations = null;
        retryAt = 0;
        phase.setValue(Phase.IDLE);
    }

    @Override protected void onCleared() {
        clear();
        worker.shutdownNow();
    }
}
