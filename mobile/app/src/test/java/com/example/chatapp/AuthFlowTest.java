package com.example.chatapp;

import static org.junit.Assert.*;
import android.content.Context;
import android.widget.EditText;
import androidx.test.core.app.ApplicationProvider;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.auth.RegisterActivity;
import com.example.chatapp.core.storage.LocalAccount;
import com.example.chatapp.core.storage.LocalStore;
import com.google.android.material.textfield.TextInputLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=ChatAppApplication.class)
public class AuthFlowTest {
    @Test public void invalidLoginCannotBypassAuthentication() {
        Context context=ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("luma_local_v3",Context.MODE_PRIVATE).edit().clear().commit();
        try(ActivityController<LoginActivity> controller=Robolectric.buildActivity(LoginActivity.class).setup()) {
            LoginActivity screen=controller.get();
            ((EditText)screen.findViewById(R.id.authEmail)).setText("invalid");
            ((EditText)screen.findViewById(R.id.authPassword)).setText("short");
            screen.findViewById(R.id.authLoginButton).performClick();
            assertNotNull(((TextInputLayout)screen.findViewById(R.id.authEmailLayout)).getError());
            assertNotNull(((TextInputLayout)screen.findViewById(R.id.authPasswordLayout)).getError());
            assertFalse(LocalStore.get(context).isSignedIn());
        }
    }
    @Test public void localAccountRequiresCorrectPassword() {
        Context context=ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("luma_accounts_v3",Context.MODE_PRIVATE).edit().clear().commit();
        LocalAccount account=LocalAccount.get(context);
        assertTrue(account.register("Người dùng", "User@Example.com", "strong-password-123"));
        assertFalse(account.login("user@example.com","wrong-password"));
        assertTrue(account.login("user@example.com","strong-password-123"));
        assertFalse(account.register("Khác", "other@example.com", "another-password"));
        assertFalse(context.getSharedPreferences("luma_accounts_v3",Context.MODE_PRIVATE).getAll().toString().contains("strong-password-123"));
    }
}
