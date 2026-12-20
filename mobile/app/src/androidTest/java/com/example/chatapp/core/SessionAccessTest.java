package com.example.chatapp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.MainActivity;
import com.example.chatapp.R;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.chat.ChatListActivity;
import com.example.chatapp.core.navigation.NavigationHelper;
import com.example.chatapp.core.storage.SessionManager.Session;
import com.example.chatapp.group.GroupListActivity;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SessionAccessTest {
    @Before
    @After
    public void resetSession() {
        ChatActivity.clearSession();
    }

    @Test
    public void launcherIgnoresUntrustedExtrasAndOpensTheExistingLoginScreen() {
        Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        Context app = runner.getTargetContext();
        Intent launch = new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("accountId", 42L).putExtra("accessToken", "untrusted");
        Instrumentation.ActivityMonitor login = runner.addMonitor(LoginActivity.class.getName(), null, false);
        try (ActivityScenario<MainActivity> welcome = ActivityScenario.launch(launch)) {
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(R.id.welcomeLogin))
                    .perform(androidx.test.espresso.action.ViewActions.click());
            LoginActivity host = (LoginActivity) runner.waitForMonitorWithTimeout(login, 15000);
            assertNotNull(host);
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                try {
                    assertNull(host.getIntent().getExtras());
                    checkSignedOut(host);
                } finally {
                    host.finish();
                }
            });
        } finally {
            runner.removeMonitor(login);
        }
    }

    @Test public void loginRemainsUsableAfterRecreation() {
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            screen.onActivity(SessionAccessTest::checkSignedOut);
            screen.recreate();
            screen.onActivity(SessionAccessTest::checkSignedOut);
        }
    }

    private static void checkSignedOut(LoginActivity activity) {
        assertTrue(activity.findViewById(R.id.authPhone).isEnabled());
        assertTrue(activity.findViewById(R.id.authPassword).isEnabled());
        assertTrue(activity.findViewById(R.id.authLoginButton).isEnabled());
        assertTrue(activity.findViewById(R.id.authRegisterButton).isEnabled());
        assertTrue(activity.findViewById(R.id.authForgotButton).isEnabled());
    }

    @Test
    public void verifiedHandoffRoutesOnceAndLogoutClearsTheTask() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            LaunchCapture context = new LaunchCapture(InstrumentationRegistry.getInstrumentation().getTargetContext());
            AtomicReference<String> token = new AtomicReference<>("test-only");
            Supplier<String> source = token::get;
            Session session = NavigationHelper.onAuthenticated(context, 42, source);
            try {
                assertLauncherReset(context.launch);
                assertTrue(NavigationHelper.openChatIfSignedIn(context));
                assertEquals(ChatListActivity.class.getName(), context.launch.getComponent().getClassName());
                assertNull(context.launch.getExtras());
                assertNull(context.launch.getData());
                context.launch = null;
                token.set("refreshed");
                assertSame(session, NavigationHelper.onAuthenticated(context, 42, source));
                assertNull(context.launch);
                assertEquals("refreshed", session.get());
            } finally {
                NavigationHelper.onSignedOut(context, session);
            }
            assertLauncherReset(context.launch);
            assertNull(session.get());
            assertFalse(NavigationHelper.openChatIfSignedIn(context));
        });
    }

    @Test
    public void expiredSourceCannotReopenChat() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            LaunchCapture context = new LaunchCapture(InstrumentationRegistry.getInstrumentation().getTargetContext());
            AtomicReference<String> token = new AtomicReference<>("test-only");
            Session session = NavigationHelper.onAuthenticated(context, 42, token::get);
            try {
                token.set(null);
                context.launch = null;
                assertFalse(NavigationHelper.openChatIfSignedIn(context));
                assertNull(context.launch);
                token.set("late");
                assertNull(session.get());
            } finally {
                NavigationHelper.onSignedOut(context, session);
            }
        });
    }

    private static void assertLauncherReset(Intent intent) {
        assertEquals(MainActivity.class.getName(), intent.getComponent().getClassName());
        int reset = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;
        assertEquals(reset, intent.getFlags() & reset);
        assertNull(intent.getExtras());
        assertNull(intent.getData());
    }

    @Test
    public void chatAndGroupsCloseWithoutASession() {
        try (ActivityScenario<ChatListActivity> chat = ActivityScenario.launch(ChatListActivity.class)) {
            assertEquals(Lifecycle.State.DESTROYED, chat.getState());
        }
        try (ActivityScenario<GroupListActivity> groups = ActivityScenario.launch(GroupListActivity.class)) {
            assertEquals(Lifecycle.State.DESTROYED, groups.getState());
        }
    }

    @Test
    public void replayingChatIntentAfterLogoutCannotRestoreSession() {
        LaunchCapture context = new LaunchCapture(InstrumentationRegistry.getInstrumentation().getTargetContext());
        // Capture the real navigation request without starting an authenticated screen or making a request.
        ChatActivity.open(context, URI.create("https://example.invalid"), 42L, () -> {
            throw new AssertionError("Navigation must not read credentials");
        });
        Intent intent = context.launch;
        assertNotNull(intent);
        assertEquals(ChatListActivity.class.getName(), intent.getComponent().getClassName());
        assertNull(intent.getData());
        assertTrue(intent.getExtras() == null || intent.getExtras().isEmpty());

        ChatActivity.clearSession();
        try (ActivityScenario<ChatListActivity> chat = ActivityScenario.launch(intent)) {
            assertEquals(Lifecycle.State.DESTROYED, chat.getState());
        }
    }

    private static final class LaunchCapture extends ContextWrapper {
        Intent launch;

        LaunchCapture(Context base) {
            super(base);
        }

        @Override
        public void startActivity(Intent intent) {
            launch = intent;
        }
    }
}
