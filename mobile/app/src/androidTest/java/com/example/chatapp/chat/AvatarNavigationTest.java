package com.example.chatapp.chat;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupAddFriendActivity;
import com.example.chatapp.group.GroupConversationActivity;
import com.example.chatapp.group.GroupDetailActivity;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AvatarNavigationTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context app = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent ignored) {}
    };
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private volatile boolean wrongUser;
    private volatile boolean friend = true;
    private volatile boolean blocked;
    private volatile String pendingView;
    private volatile boolean failInvitations;
    private volatile String sentCard;
    private volatile boolean historyCard;

    @Before public void open() {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            paths.add(path);
            int status = 200;
            String body = "{\"items\":[],\"hasMore\":false}";
            if (path.equals("/api/v1/users/search")) {
                assertEquals("+84901234567", chain.request().url().queryParameter("keyword"));
                body = "{\"items\":[{\"userId\":3,\"displayName\":\"Lan\",\"relationship\":\"NONE\"}],\"hasMore\":false}";
            } else if (path.equals("/api/v1/conversations")) {
                body = "{\"items\":[{\"conversationId\":\"17\",\"type\":\"DIRECT\",\"name\":\"Lan\","
                        + "\"unreadCount\":0}],\"hasMore\":false}";
            } else if (path.equals("/api/v1/conversations/17")) {
                body = "{\"conversationId\":\"17\",\"name\":\"Lan\",\"type\":\"DIRECT\","
                        + "\"members\":[{\"userId\":\"3\"},{\"userId\":\"2\"}]}";
            } else if (path.equals("/api/v1/conversations/42") || path.equals("/api/v1/groups/42")) {
                body = "{\"conversationId\":\"42\",\"name\":\"Team\",\"type\":\"GROUP\",\"status\":\"ACTIVE\","
                        + "\"members\":[{\"userId\":\"2\",\"displayName\":\"An\",\"role\":\"MEMBER\"},"
                        + "{\"userId\":\"3\",\"displayName\":\"Lan\",\"role\":\"OWNER\"}]}";
            } else if (historyCard && path.equals("/api/v1/conversations/17/messages")
                    && chain.request().method().equals("GET")) {
                body = chain.request().url().queryParameter("after") == null
                        ? "{\"items\":[{\"messageId\":\"71\",\"conversationId\":\"17\",\"type\":\"TEXT\","
                        + "\"text\":\"QALL · Lan\\nqall://user/3\",\"sender\":{\"userId\":\"3\",\"displayName\":\"Lan\"},"
                        + "\"createdAt\":\"2026-12-17T18:15:45Z\",\"attachments\":[]}],\"syncCursor\":\"s71\",\"hasMore\":false}"
                        : "{\"items\":[],\"hasMore\":false}";
            } else if (path.equals("/api/v1/files/25/thumbnail") || path.equals("/api/v1/files/26/thumbnail")) {
                android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                        24, 10, android.graphics.Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(0xff345678);
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bytes);
                bitmap.recycle();
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("fixture").body(ResponseBody.create(bytes.toByteArray(),
                                okhttp3.MediaType.get("image/jpeg"))).build();
            } else if (path.equals("/api/v1/users/3")) {
                body = "{\"userId\":\"" + (wrongUser ? "4" : "3") + "\",\"displayName\":\"Lan\",\"bio\":\"Hello\","
                        + (historyCard ? "\"coverFileId\":\"25\",\"avatarFileId\":\"26\"," : "")
                        + "\"friend\":" + friend + ",\"blockedByMe\":" + blocked + ",\"canContact\":" + !blocked + "}";
            } else if (path.equals("/api/v1/friend-activity") && "3".equals(chain.request().url().queryParameter("peer"))) {
                String view = chain.request().url().queryParameter("view");
                if (failInvitations) status = 503;
                else if (view != null && view.equals(pendingView)) {
                    body = "{\"items\":[" + invitation("sent".equals(view), "PENDING") + "],\"hasMore\":false}";
                }
            } else if (path.equals("/api/v1/friend-requests") && chain.request().method().equals("POST")) {
                okio.Buffer buffer = new okio.Buffer();
                chain.request().body().writeTo(buffer);
                if (pendingView != null || !"{\"receiverId\":3}".equals(buffer.readUtf8())) status = 409;
                else {
                    pendingView = "sent";
                    status = 201;
                    body = invitation(true, "PENDING");
                }
            } else if (path.equals("/api/v1/friend-requests/81") && chain.request().method().equals("DELETE")
                    && "sent".equals(pendingView)) {
                pendingView = null;
                status = 204;
                body = "";
            } else if (path.equals("/api/v1/friend-requests/81/accept") && chain.request().method().equals("POST")
                    && "received".equals(pendingView)) {
                pendingView = null;
                friend = true;
                body = invitation(false, "ACCEPTED");
            } else if (path.equals("/api/v1/users/me/blocks/3")) {
                blocked = chain.request().method().equals("PUT");
                status = 204;
                body = "";
            } else if (path.equals("/api/v1/friends/3") && chain.request().method().equals("DELETE")) {
                friend = false;
                status = 204;
                body = "";
            } else if (path.equals("/api/v1/conversations/17/messages") && chain.request().method().equals("POST")) {
                okio.Buffer buffer = new okio.Buffer();
                chain.request().body().writeTo(buffer);
                try {
                    org.json.JSONObject request = new org.json.JSONObject(buffer.readUtf8());
                    sentCard = request.getString("text");
                    body = "{\"messageId\":\"91\",\"conversationId\":\"17\",\"type\":\"TEXT\","
                            + "\"sender\":{\"userId\":\"2\"},\"attachments\":[],\"clientMessageId\":\""
                            + request.getString("clientMessageId") + "\"}";
                    status = 201;
                } catch (org.json.JSONException invalid) { throw new java.io.IOException(invalid); }
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body(ResponseBody.create(body, null)).build();
        }).build();
        runner.runOnMainSync(() -> ChatActivity.open(app, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline, ChatRealtimeConnectionTest.Socket::new));
    }

    @After public void close() {
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    private static String invitation(boolean sent, String status) {
        return "{\"requestId\":81,\"senderId\":" + (sent ? 2 : 3) + ",\"receiverId\":" + (sent ? 3 : 2)
                + ",\"status\":\"" + status + "\",\"otherUser\":{\"userId\":3,\"displayName\":\"Lan\"}}";
    }

    @Test public void contactStripOpensFriendSearchWithRequestControls() {
        try (ActivityScenario<ChatListActivity> ignored =
                     ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            await(ChatListActivity.class, a -> {
                ViewGroup strip = a.findViewById(R.id.contactStrip);
                View add = strip.getChildAt(0);
                if (add == null || !add.isShown()) return false;
                assertEquals(a.getString(R.string.quick_friend),
                        add.<TextView>findViewById(R.id.chatContactName).getText().toString());
                return add.performClick();
            });
            // A resumed activity may still be waiting for the system to route Back to its window.
            await(GroupAddFriendActivity.class, a -> a.hasWindowFocus()
                    && a.findViewById(R.id.groupSearchFriendInput).isShown()
                    && a.findViewById(R.id.groupSearchFriendButton).isShown()
                    && a.<TextView>findViewById(R.id.groupSearchFriendInput).getInputType()
                    == android.text.InputType.TYPE_CLASS_PHONE);
            runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            await(ChatListActivity.class, a -> true);
        }
    }

    @Test public void addFriendRejectsPartialInputAndSearchesByFullPhone() {
        try (ActivityScenario<GroupAddFriendActivity> ignored =
                     ActivityScenario.launch(new Intent(app, GroupAddFriendActivity.class))) {
            await(GroupAddFriendActivity.class, activity -> {
                View button = activity.findViewById(R.id.groupSearchFriendButton);
                if (!button.isEnabled()) return false;
                TextView input = activity.findViewById(R.id.groupSearchFriendInput);
                input.setText("09012");
                button.performClick();
                assertEquals(activity.getString(R.string.auth_phone_invalid), input.getError().toString());
                input.setText("+84901234567");
                return button.performClick();
            });
            await(GroupAddFriendActivity.class, activity -> {
                androidx.recyclerview.widget.RecyclerView list = activity.findViewById(R.id.groupFriendRecycler);
                return list.isShown() && list.getAdapter().getItemCount() == 1;
            });
            assertEquals(1, java.util.Collections.frequency(paths, "/api/v1/users/search"));
        }
    }

    private void awaitInvitation(int label) {
        await(PublicProfileActivity.class, a -> text(a, R.id.profileAddFriend, a.getString(label))
                && a.findViewById(R.id.profileAddFriend).isEnabled()
                && a.findViewById(R.id.profileMessage).isShown() && !a.findViewById(R.id.profileCall).isShown());
    }

    @Test public void profileSendsOnceAndCanWithdrawAfterRecreation() {
        friend = false;
        try (ActivityScenario<PublicProfileActivity> screen =
                     ActivityScenario.launch(PublicProfileActivity.forUser(app, 3))) {
            awaitInvitation(R.string.profile_add_friend);
            screen.onActivity(a -> {
                a.findViewById(R.id.profileAddFriend).performClick();
                a.findViewById(R.id.profileAddFriend).performClick();
            });
            awaitInvitation(R.string.group_requests_sent);
            screen.recreate();
            awaitInvitation(R.string.group_requests_sent);
            click(PublicProfileActivity.class, R.id.profileAddFriend);
            confirmDialog();
            awaitInvitation(R.string.profile_add_friend);
            assertNull(pendingView);
            assertEquals(1, java.util.Collections.frequency(paths, "/api/v1/friend-requests"));
        }
    }

    @Test public void failedLookupRetriesBeforeAcceptingIncomingInvitation() {
        friend = false;
        pendingView = "received";
        failInvitations = true;
        try (ActivityScenario<PublicProfileActivity> ignored =
                     ActivityScenario.launch(PublicProfileActivity.forUser(app, 3))) {
            awaitInvitation(R.string.group_requests_retry);
            failInvitations = false;
            click(PublicProfileActivity.class, R.id.profileAddFriend);
            awaitInvitation(R.string.group_request_accept);
            click(PublicProfileActivity.class, R.id.profileAddFriend);
            await(PublicProfileActivity.class, a -> friend && a.findViewById(R.id.profileCall).isShown()
                    && !a.findViewById(R.id.profileAddFriend).isShown());
            assertFalse(paths.contains("/api/v1/friend-requests"));
        }
    }

    @Test public void groupHeaderOpensDetailsThenMemberOpensReadOnlyProfile() {
        try (ActivityScenario<GroupConversationActivity> ignored =
                     ActivityScenario.launch(GroupConversationActivity.intent(app, 42, 0))) {
            click(GroupConversationActivity.class, R.id.chatConversationAvatar);
            await(GroupDetailActivity.class, a -> text(a, R.id.groupDetailName, "Team")
                    && a.findViewById(R.id.groupDetailAvatar).isShown()
                    && !a.findViewById(R.id.groupDetailAvatar).isClickable()
                    && !a.findViewById(R.id.groupRenameButton).isShown()
                    && !a.findViewById(R.id.groupChangePhotoButton).isShown()
                    && !a.findViewById(R.id.groupDetailAddMemberButton).isShown()
                    && text(a, R.id.groupPersonName, "Lan"));
            click(GroupDetailActivity.class, R.id.groupPersonAvatar);
            verifyProfile();
            click(PublicProfileActivity.class, R.id.backButton);
            click(GroupDetailActivity.class, R.id.backButton);
            await(GroupConversationActivity.class, a -> true);
            assertTrue(paths.contains("/api/v1/groups/42"));
        }
    }

    @Test public void directHeaderUsesPeerAndRejectsMismatchedProfileUntilRetry() {
        wrongUser = true;
        try (ActivityScenario<ChatConversationActivity> ignored =
                     ActivityScenario.launch(ChatConversationActivity.intent(app, 17, 0))) {
            click(ChatConversationActivity.class, R.id.chatConversationAvatar);
            await(PublicProfileActivity.class, a -> a.findViewById(R.id.publicProfileRetry).isShown()
                    && !a.findViewById(R.id.publicProfileContent).isShown());
            wrongUser = false;
            click(PublicProfileActivity.class, R.id.publicProfileRetry);
            verifyProfile();
            click(PublicProfileActivity.class, R.id.backButton);
            await(ChatConversationActivity.class, a -> true);
        }
    }

    @Test public void directRowResolvesConversationBeforeOpeningPeer() {
        try (ActivityScenario<ChatListActivity> ignored =
                     ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            click(ChatListActivity.class, R.id.chatRowAvatar);
            verifyProfile();
            assertTrue(paths.contains("/api/v1/conversations/17"));
            click(PublicProfileActivity.class, R.id.backButton);
            await(ChatListActivity.class, a -> true);
        }
    }

    @Test public void blockUnblockAndUnfriendReloadOnlyTheChosenPeer() {
        try (ActivityScenario<PublicProfileActivity> screen =
                     ActivityScenario.launch(PublicProfileActivity.forUser(app, 3))) {
            verifyProfile();
            screen.recreate();
            verifyProfile();
            assertFalse(blocked);
            click(PublicProfileActivity.class, R.id.profileBlock);
            confirmDialog();
            await(PublicProfileActivity.class, a -> blocked && a.findViewById(R.id.profileBlock).isShown()
                    && !a.findViewById(R.id.profileAddFriend).isShown()
                    && !a.findViewById(R.id.profileCommunication).isShown());
            click(PublicProfileActivity.class, R.id.profileBlock);
            confirmDialog();
            await(PublicProfileActivity.class, a -> !blocked && a.findViewById(R.id.profileCall).isShown());
            click(PublicProfileActivity.class, R.id.profileUnfriend);
            confirmDialog();
            await(PublicProfileActivity.class, a -> !friend && a.findViewById(R.id.profileMessage).isShown()
                    && !a.findViewById(R.id.profileUnfriend).isShown() && !a.findViewById(R.id.profileCall).isShown());
            awaitInvitation(R.string.profile_add_friend);
        }
    }

    private void confirmDialog() {
        await(PublicProfileActivity.class, a -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                View positive = window.findViewById(android.R.id.button1);
                if (positive != null && positive.isShown() && positive.isEnabled()) return positive.performClick();
            }
            return false;
        });
    }

    @Test public void sharingUsesChosenConversationAndOnlyPublicContact() {
        try (ActivityScenario<PublicProfileActivity> screen =
                     ActivityScenario.launch(PublicProfileActivity.forUser(app, 3))) {
            verifyProfile();
            click(PublicProfileActivity.class, R.id.profileShare);
            await(PublicProfileActivity.class, a -> {
                for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    android.widget.ListView list = window.findViewById(R.id.chatForwardTargets);
                    if (list == null || !list.isShown() || list.getCount() != 1) continue;
                    assertNull(sentCard);
                    list.performItemClick(null, 0, 0);
                    return window.findViewById(android.R.id.button1).performClick();
                }
                return false;
            });
            await(PublicProfileActivity.class, a -> sentCard != null);
            assertEquals(ContactCard.encode(3, "Lan"), sentCard);
            assertEquals(3, ContactCard.user(sentCard));
        }
    }

    @Test public void cardOpensVerifiedProfileWithCover() {
        historyCard = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(app, 17, 0))) {
            await(ChatConversationActivity.class, a -> text(a, R.id.chatContactName, "Lan")
                    && text(a, R.id.chatContactOpen, a.getString(R.string.profile_card_open))
                    && a.<android.widget.ImageView>findViewById(R.id.chatContactAvatar).getDrawable()
                            instanceof android.graphics.drawable.BitmapDrawable
                    && !a.findViewById(R.id.chatMessageText).isShown());
            assertTrue(paths.contains("/api/v1/files/26/thumbnail"));
            click(ChatConversationActivity.class, R.id.chatContactCard);
            verifyProfile();
            await(PublicProfileActivity.class, a -> a.findViewById(R.id.profileCover).isShown()
                    && !a.findViewById(R.id.profileCoverAction).isShown());
            assertTrue(paths.contains("/api/v1/users/3"));
            assertTrue(paths.contains("/api/v1/files/25/thumbnail"));
            click(PublicProfileActivity.class, R.id.backButton);
        }
    }

    @Test public void messageButtonReturnsToExistingChatWithoutCreatingAnotherOne() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(app, 17, 0))) {
            click(ChatConversationActivity.class, R.id.chatConversationAvatar);
            verifyProfile();
            click(PublicProfileActivity.class, R.id.profileMessage);
            await(ChatConversationActivity.class, a -> true);
            assertFalse(paths.contains("/api/v1/conversations/direct"));
        }
    }

    private void verifyProfile() {
        await(PublicProfileActivity.class, a -> text(a, R.id.publicProfileName, "Lan")
                && text(a, R.id.publicProfileBio, "Hello") && a.findViewById(R.id.authEditProfileButton) == null);
        assertTrue(paths.contains("/api/v1/users/3"));
        assertFalse(paths.contains("/api/v1/users/17"));
        assertFalse(paths.contains("/api/v1/users/me"));
    }

    private static boolean text(Activity activity, int id, String value) {
        TextView view = activity.findViewById(id);
        return view != null && view.isShown() && value.contentEquals(view.getText());
    }

    private void click(Class<?> screen, int id) {
        await(screen, a -> {
            View v = a.findViewById(id);
            return v != null && v.isShown() && v.isClickable() && v.performClick();
        });
    }

    private void await(Class<?> screen, Predicate<Activity> ready) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            boolean[] done = {false};
            runner.runOnMainSync(() -> {
                for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                    if (a.getClass() == screen && !a.isFinishing()) done[0] = ready.test(a);
                }
            });
            if (done[0]) return;
            SystemClock.sleep(30);
        }
        fail("Timed out on " + screen.getSimpleName());
    }
}
