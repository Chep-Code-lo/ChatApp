package com.example.chatapp.auth;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.MainActivity;
import com.example.chatapp.R;
import com.example.chatapp.auth.password.ForgotPasswordActivity;
import com.example.chatapp.chat.ChatListActivity;
import com.example.chatapp.core.navigation.NavigationHelper;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.SessionManager;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LoginHandoffTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context context = runner.getTargetContext();

    @Test public void existingRegistrationAndRecoveryFormsOpenFromLogin() {
        checkButton(R.id.authRegisterButton, RegisterActivity.class, R.id.authRegisterSubmit);
        checkButton(R.id.authForgotButton, ForgotPasswordActivity.class, R.id.authRecoveryPhoneLayout);
    }

    private void checkButton(int button, Class<? extends Activity> target, int field) {
        Instrumentation.ActivityMonitor monitor = runner.addMonitor(target.getName(), null, false);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            screen.onActivity(host -> assertTrue(host.findViewById(button).performClick()));
            Activity form = runner.waitForMonitorWithTimeout(monitor, 10000);
            assertNotNull(form);
            runner.runOnMainSync(() -> {
                assertNotNull(form.findViewById(field));
                form.finish();
            });
        } finally {
            runner.removeMonitor(monitor);
        }
    }

    @Test public void loginSavesSessionAndOpensChatWithoutCredentialsInIntents() throws Exception {
        AuthSessionManager sessions = AndroidSessions.get(context);
        assumeTrue("Requires an empty test profile", sessions.restore() == null);
        AtomicInteger posts = new AtomicInteger();
        OkHttpClient offline = new OkHttpClient.Builder()
                .dns(host -> { throw new AssertionError("Unexpected network call"); })
                .addInterceptor(chain -> {
                    posts.incrementAndGet();
                    String response = "{\"user\":{\"userId\":\"42\",\"displayName\":\"Fixture\"},"
                            + "\"accessToken\":\"offline-login\",\"refreshToken\":\"offline-refresh\"}";
                    return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .message("fixture").code(200).body(ResponseBody.create(response, null)).build();
                }).build();
        CountDownLatch reset = new CountDownLatch(1);
        AtomicReference<Intent> launch = new AtomicReference<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (intent.getComponent() == null
                        || !MainActivity.class.getName().equals(intent.getComponent().getClassName())) return null;
                launch.set(intent);
                reset.countDown();
                // Capture navigation before any real Chat connection can start.
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
            }
        };
        LoginActivity.Services original = LoginActivity.services;
        LoginActivity.services = new LoginIntegration(offline);
        runner.addMonitor(monitor);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            screen.onActivity(host -> {
                host.<EditText>findViewById(R.id.authPhone).setText("12345678");
                host.<EditText>findViewById(R.id.authPassword).setText("fixture");
                host.findViewById(R.id.authLoginButton).performClick();
                assertFalse(host.findViewById(R.id.authLoginButton).isEnabled());
            });
            assertTrue(reset.await(20, TimeUnit.SECONDS));
            assertNull(launch.get().getExtras());
            assertNull(launch.get().getData());
            assertEquals(1, posts.get());
            AuthSessionManager.Handle saved = sessions.currentHandle();
            assertNotNull(saved);
            assertEquals(42L, saved.accountId);
            assertEquals("offline-login", saved.get());
            runner.runOnMainSync(() -> {
                assertTrue(NavigationHelper.openChatIfSignedIn(capture(launch)));
                assertEquals(ChatListActivity.class.getName(), launch.get().getComponent().getClassName());
                assertNull(launch.get().getExtras());
                assertNull(launch.get().getData());
            });
        } finally {
            runner.removeMonitor(monitor);
            LoginActivity.services = original;
            AuthSessionManager.Handle saved = sessions.currentHandle();
            if (saved != null && "offline-login".equals(saved.get())) {
                runner.runOnMainSync(() -> {
                    Context sink = capture(launch);
                    SessionManager.Session bound = NavigationHelper.onAuthenticated(sink, saved.accountId, saved);
                    NavigationHelper.onSignedOut(sink, bound);
                });
                sessions.clear(saved);
            }
        }
    }

    private Context capture(AtomicReference<Intent> launch) {
        return new ContextWrapper(context) {
            @Override public void startActivity(Intent intent) { launch.set(intent); }
        };
    }
}
