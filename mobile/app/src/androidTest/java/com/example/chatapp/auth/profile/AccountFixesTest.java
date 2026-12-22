package com.example.chatapp.auth.profile;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.auth.RegisterActivity;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.google.android.material.textfield.TextInputLayout;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AccountFixesTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test
    public void denyingCameraKeepsEditedNameAndOffersGallery() throws Exception {
        assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA)
                != android.content.pm.PackageManager.PERMISSION_GRANTED);
        AuthSessionManager sessions = AndroidSessions.get(context);
        assumeTrue(sessions.restore() == null);
        var handle = sessions.login(sessions.beginLogin(), 99L, "offline-a", "offline-r");
        try (ActivityScenario<EditProfileActivity> screen = ActivityScenario.launch(
                new Intent(context, EditProfileActivity.class).putExtra("name", "Minh").putExtra("bio", ""))) {
            screen.onActivity(host -> {
                host.<EditText>findViewById(R.id.authName).setText("Minh Anh");
                host.findViewById(R.id.authAvatarContainer).performClick();
            });
            UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            var info = automation.getServiceInfo();
            int originalFlags = info.flags;
            try {
                info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                automation.setServiceInfo(info);
                onView(withText(R.string.auth_take_photo)).perform(click());
                denyCamera(automation);
            } finally {
                info.flags = originalFlags;
                automation.setServiceInfo(info);
            }
            onView(withText(R.string.auth_camera_permission)).check(matches(isDisplayed()));
            onView(withText(R.string.auth_change_photo)).check(matches(isDisplayed()));
            screen.onActivity(host -> assertEquals("Minh Anh",
                    host.<EditText>findViewById(R.id.authName).getText().toString()));
        } finally {
            sessions.clear(handle);
        }
    }

    private void denyCamera(UiAutomation automation) {
        boolean clicked = false;
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = automation.getRootInActiveWindow();
            if (root != null) {
                if (android.text.TextUtils.equals(context.getPackageName(), root.getPackageName())) {
                    if (!root.findAccessibilityNodeInfosByText(context.getString(R.string.auth_camera_permission)).isEmpty())
                        return; // Wait for the app dialog to regain focus before Espresso resumes.
                } else if (!clicked) {
                    clicked = clickDeny(root);
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("The app did not show the camera permission explanation after denial");
    }

    private static boolean clickDeny(AccessibilityNodeInfo node) {
        String id = node.getViewIdResourceName();
        if (id != null && (id.endsWith(":id/permission_deny_button")
                || id.endsWith(":id/permission_deny_and_dont_ask_again_button"))
                && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        for (int index = 0; index < node.getChildCount(); index++) {
            var child = node.getChild(index);
            if (child != null && clickDeny(child)) return true;
        }
        return false;
    }

    @Test
    public void registerAcceptsTrimmedEmailWithoutNetworkCall() {
        try (ActivityScenario<RegisterActivity> screen = ActivityScenario.launch(RegisterActivity.class)) {
            screen.onActivity(host -> {
                host.<EditText>findViewById(R.id.authName).setText("An Nguyen");
                host.<EditText>findViewById(R.id.authPhone).setText("0901234567");
                host.<EditText>findViewById(R.id.authEmail).setText("  an.nguyen@example.com  ");
                // Leave password blank so validation stops before any network request.
                host.findViewById(R.id.authRegisterSubmit).performClick();
                assertNull(host.<TextInputLayout>findViewById(R.id.authNameLayout).getError());
                assertNull(host.<TextInputLayout>findViewById(R.id.authPhoneLayout).getError());
                assertNull(host.<TextInputLayout>findViewById(R.id.authEmailLayout).getError());
                assertNotNull(host.<TextInputLayout>findViewById(R.id.authPasswordLayout).getError());
            });
        }
    }

    @Test
    public void editProfileClearsNameErrorOnEditAndUsesBlankInitialsFallback() throws Exception {
        AuthSessionManager sessions = AndroidSessions.get(context);
        assumeTrue("Requires an empty test profile", sessions.restore() == null);
        AuthSessionManager.Handle handle = sessions.login(sessions.beginLogin(), 99L, "offline-a", "offline-r");
        try {
            Intent intent = new Intent(context, EditProfileActivity.class)
                    .putExtra("name", "")
                    .putExtra("bio", "")
                    .putExtra("avatarId", 0L);
            try (ActivityScenario<EditProfileActivity> screen = ActivityScenario.launch(intent)) {
                screen.onActivity(host -> {
                    TextView initials = host.findViewById(R.id.authAvatarInitials);
                    TextInputLayout nameLayout = host.findViewById(R.id.authNameLayout);
                    EditText name = host.findViewById(R.id.authName);
                    assertEquals("", initials.getText().toString());
                    host.findViewById(R.id.authSaveProfileButton).performClick();
                    assertNotNull(nameLayout.getError());
                    name.setText("Minh");
                    assertNull(nameLayout.getError());
                    assertEquals("M", initials.getText().toString());
                    assertNotNull(host.findViewById(R.id.authAvatarContainer));
                });
            }
        } finally {
            sessions.clear(handle);
        }
    }
}
