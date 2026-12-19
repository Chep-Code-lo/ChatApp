package com.example.chatapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;

import android.content.Context;
import android.content.Intent;
import android.os.Parcelable;
import android.text.InputType;
import android.util.SparseArray;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.auth.ProfileActivity;
import com.example.chatapp.chat.ChatActivity;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AuthFlowTest {
    @Test
    public void signedOutLauncherOpensBothPublicFormsAndReturnsToLogin() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent launch = new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("accountId", 42L).putExtra("accessToken", "untrusted");
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(launch)) {
            screen.onActivity(AuthFlowTest::checkLogin);
            screen.recreate();
            screen.onActivity(AuthFlowTest::checkLogin);
            onView(withId(R.id.authRegisterButton)).perform(click());
            onView(withId(R.id.authNameLayout)).check(matches(isDisplayed()));
            pressBack();
            onView(withId(R.id.authForgotButton)).perform(click());
            onView(withId(R.id.authRecoveryPhoneLayout)).check(matches(isDisplayed()));
            pressBack();
            onView(withId(R.id.authLoginButton)).check(matches(isDisplayed()));
        }
    }

    private static void checkLogin(MainActivity activity) {
        assertTrue(activity.findViewById(R.id.authPhone).isEnabled());
        assertTrue(activity.findViewById(R.id.authPassword).isEnabled());
        assertTrue(activity.findViewById(R.id.authLoginButton).isEnabled());
        assertTrue(activity.findViewById(R.id.authRegisterButton).isEnabled());
        assertTrue(activity.findViewById(R.id.authForgotButton).isEnabled());
    }

    @Test
    public void profileCannotBeOpenedWithoutASession() {
        ChatActivity.clearSession();
        try (ActivityScenario<ProfileActivity> profile = ActivityScenario.launch(ProfileActivity.class)) {
            assertEquals(Lifecycle.State.DESTROYED, profile.getState());
        }
    }

    @Test
    public void passwordsDoNotSurviveFormRecreation() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = new ContextThemeWrapper(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_ChatApp);
            checkPasswordState(context, R.layout.auth_activity_login, R.id.authPassword);
            checkPasswordState(context, R.layout.auth_activity_register,
                    R.id.authPassword, R.id.authConfirmPassword);
        });
    }

    private static void checkPasswordState(Context context, int layout, int... fields) {
        LayoutInflater inflater = LayoutInflater.from(context);
        FrameLayout parent = new FrameLayout(context);
        View form = inflater.inflate(layout, parent, false);
        for (int id : fields) {
            EditText password = form.findViewById(id);
            assertEquals(0, password.length());
            assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    password.getInputType() & InputType.TYPE_MASK_VARIATION);
            assertFalse(password.isSaveEnabled());
            password.setText("test-only");
        }

        SparseArray<Parcelable> state = new SparseArray<>();
        form.saveHierarchyState(state);
        View recreated = inflater.inflate(layout, parent, false);
        recreated.restoreHierarchyState(state);
        for (int id : fields) {
            assertNull(state.get(id));
            assertEquals(0, recreated.<EditText>findViewById(id).length());
        }
    }
}
