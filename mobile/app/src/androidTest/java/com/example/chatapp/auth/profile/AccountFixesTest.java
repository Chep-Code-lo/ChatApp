package com.example.chatapp.auth.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.content.Intent;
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
