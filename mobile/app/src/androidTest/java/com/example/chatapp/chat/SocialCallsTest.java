package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.RootMatchers.isPlatformPopup;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import com.example.chatapp.group.GroupFriendRequestsActivity;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Local interceptors only. No account, WebSocket, camera or microphone is needed. */
@RunWith(AndroidJUnit4.class)
public class SocialCallsTest {
    private final Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation()
            .getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent intent) {}
    };
    private volatile String status = "PENDING";
    private final AtomicBoolean rejected = new AtomicBoolean();
    private static final String EMPTY = "{\"items\":[],\"hasMore\":false}";
    private static final String TIME = "2026-12-18T10:15:45Z";

    private String request() {
        return "{\"requestId\":\"51\",\"senderId\":\"3\",\"receiverId\":\"7732\",\"status\":\""+status
                +"\",\"occurredAt\":\""+TIME+"\",\"createdAt\":\""+TIME
                +"\",\"otherUser\":{\"userId\":\"3\",\"displayName\":\"Lan\"}}";
    }

    private void open(boolean group) {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String data = EMPTY;
            if (path.endsWith("/conversations/17")) {
                data = "{\"conversationId\":\"17\",\"name\":\"Lan\",\"type\":\""+(group ? "GROUP" : "DIRECT")
                        +"\",\"members\":[{\"userId\":\"7732\"},{\"userId\":\"3\"}]}";
            } else if (path.endsWith("/call-history")) {
                data = "{\"items\":[{\"callId\":\"23\",\"callerId\":\"3\",\"media\":\"VIDEO\","
                        +"\"status\":\"MISSED\",\"createdAt\":\""+TIME+"\",\"endedAt\":\""+TIME+"\"}],\"hasMore\":false}";
            } else if (path.endsWith("/friend-activity")) {
                String view = chain.request().url().queryParameter("view");
                if ("all".equals(view) || ("PENDING".equals(status) && "received".equals(view)
                        && "3".equals(chain.request().url().queryParameter("peer"))))
                    data = "{\"items\":["+request()+"],\"hasMore\":false}";
            } else if (path.endsWith("/friend-requests/51/accept") || path.endsWith("/friend-requests/51/reject")) {
                assertEquals("POST",chain.request().method());
                status = path.endsWith("/accept") ? "ACCEPTED" : "REJECTED";
                data = request();
            } else if (path.endsWith("/call-rooms/18")) {
                data = "{\"roomId\":\"18\",\"conversationId\":\"17\",\"title\":\"Lan\",\"media\":\"VIDEO\","
                        +"\"callerId\":\"3\",\"membership\":\"INVITED\",\"status\":\"RINGING\",\"createdAt\":\""
                        +Instant.now()+"\",\"participants\":[{\"userId\":\"3\",\"displayName\":\"Lan\"}]}";
            } else if (path.endsWith("/call-rooms/18/decline")) {
                rejected.set(true);
            } else if (path.endsWith("/calls/86") || path.endsWith("/calls/86/reject")) {
                boolean decline = path.endsWith("/reject");
                if (decline) rejected.set(true);
                data = "{\"callId\":\"86\",\"callerId\":\"3\",\"calleeId\":\"7732\",\"status\":\""
                        +(decline ? "REJECTED" : "RINGING")+"\",\"expiresAt\":\""+Instant.now().plusSeconds(30)+"\"}";
            } else if (path.endsWith("/users/3")) {
                data = "{\"userId\":\"3\",\"displayName\":\"Lan\"}";
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(data,null)).build();
        }).build();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ChatActivity.open(context,
                URI.create("https://example.invalid"),7732,() -> "fixture",List.of(),offline));
    }

    @After public void close() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(ChatActivity::clearSession);
        context.getSharedPreferences("social.seen",Context.MODE_PRIVATE).edit().remove("7732").apply();
    }

    private static <T extends ChatActivity> void await(ActivityScenario<T> scenario, Predicate<T> check) {
        AtomicBoolean ready = new AtomicBoolean();
        long deadline = SystemClock.uptimeMillis()+20_000;
        while (SystemClock.uptimeMillis()<deadline) {
            scenario.onActivity(host -> ready.set(check.test(host)));
            if (ready.get()) return;
            SystemClock.sleep(50);
        }
        fail("Expected social or call state was not reached");
    }

    @Test public void acceptInChatThenSeeHistory() {
        open(false);
        try (ActivityScenario<ChatConversationActivity> scenario =
                     ActivityScenario.launch(ChatConversationActivity.intent(context,17,0))) {
            await(scenario,host -> host.findViewById(R.id.chatFriendRequest).isShown()
                    && host.findViewById(R.id.chatCallCard) != null);
            scenario.onActivity(host -> {
                RecyclerView list = host.findViewById(R.id.chatMessagesList);
                MessageAdapter adapter = (MessageAdapter) list.getAdapter();
                assertEquals(1,adapter.getItemCount());
                assertEquals(0,adapter.messageIdAt(0));
                assertTrue(host.findViewById(R.id.requestDecline).isShown());
                host.refreshCallHistory();
                host.findViewById(R.id.requestAccept).performClick();
            });
            await(scenario,host -> "ACCEPTED".equals(status) && !host.findViewById(R.id.chatFriendRequest).isShown());
            scenario.onActivity(host -> assertEquals(1,host.<RecyclerView>findViewById(R.id.chatMessagesList)
                    .getAdapter().getItemCount()));
        }
        try (ActivityScenario<GroupFriendRequestsActivity> scenario = ActivityScenario.launch(
                new Intent(context,GroupFriendRequestsActivity.class).putExtra(GroupFriendRequestsActivity.ACTIVITY,true))) {
            await(scenario,host -> {
                TextView name = host.findViewById(R.id.groupPersonName);
                return name != null && host.getString(R.string.social_you_accepted,"Lan").contentEquals(name.getText())
                        && host.findViewById(R.id.requestActions).getVisibility() == View.GONE;
            });
        }
    }

    @Test public void declineFriendInConversation() {
        open(false);
        try (ActivityScenario<ChatConversationActivity> scenario =
                     ActivityScenario.launch(ChatConversationActivity.intent(context,17,0))) {
            await(scenario,host -> host.findViewById(R.id.chatFriendRequest).isShown());
            scenario.onActivity(host -> host.findViewById(R.id.requestDecline).performClick());
            await(scenario,host -> "REJECTED".equals(status) && !host.findViewById(R.id.chatFriendRequest).isShown());
        }
    }

    @Test public void directVoiceUsesTheSameAnswerAndDeclineActions() {
        open(false);
        try (ActivityScenario<ChatConversationActivity> scenario =
                     ActivityScenario.launch(ChatConversationActivity.intent(context,17,0))) {
            scenario.onActivity(host -> host.calls.changed(86));
            await(scenario,host -> host.calls.incomingId() == 86);
            onView(withId(R.id.rtcAcceptButton)).inRoot(isDialog()).check(matches(isDisplayed()));
            onView(withId(R.id.rtcEndButton)).inRoot(isDialog()).perform(click());
            await(scenario,host -> rejected.get() && !host.calls.isActive());
        }
    }

    @Test public void groupButtonsAndIncomingVideoDecline() throws Exception {
        open(true);
        JSONObject event = new JSONObject().put("roomId","18").put("callerId","3").put("status","RINGING");
        try (ActivityScenario<ChatConversationActivity> scenario = ActivityScenario.launch(
                new Intent(context,GroupConversationActivity.class).putExtra("chat_id","17"))) {
            await(scenario,host -> host.findViewById(R.id.chatCallCard) != null);
            int[] width = new int[1];
            scenario.onActivity(host -> {
                width[0] = host.getResources().getConfiguration().screenWidthDp;
                assertEquals(width[0] >= 420, host.findViewById(R.id.chatVideoButton).isShown());
                assertEquals(width[0] >= 355, host.findViewById(R.id.chatCallButton).isShown());
            });
            if (width[0] < 420) {
                onView(withId(R.id.chatMenuButton)).perform(click());
                onView(withText(R.string.chat_video_call)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
                if (width[0] < 355) {
                    onView(withText(R.string.chat_call)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
                }
                androidx.test.espresso.Espresso.pressBack();
            }
            scenario.onActivity(host -> host.rooms.event("room.incoming",event));
            await(scenario,host -> host.rooms.active());
            onView(withId(R.id.rtcAcceptButton)).inRoot(isDialog()).check(matches(isDisplayed()));
            onView(withId(R.id.rtcEndButton)).inRoot(isDialog()).perform(click());
            scenario.onActivity(host -> assertFalse("Decline did not dismiss the room",host.rooms.active()));
            await(scenario,host -> !host.rooms.active() && rejected.get());
        }
    }
}
