package com.example.chatapp;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.animation.AnimationUtils;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.auth.RegisterActivity;
import com.example.chatapp.core.navigation.NavigationHelper;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.SessionRestore;

public class MainActivity extends AppCompatActivity {
    public static final String OPEN_NOTIFICATIONS = "com.example.chatapp.OPEN_NOTIFICATIONS";

    private final ActivityResultLauncher<Intent> register = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) openLogin();
            });

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean fromNotification = OPEN_NOTIFICATIONS.equals(getIntent().getAction());
        if ((!isTaskRoot() && !fromNotification) || NavigationHelper.openChatIfSignedIn(this)) {
            finish();
            return;
        }

        setContentView(R.layout.activity_main);
        LoginActivity.Restore restore = new ViewModelProvider(this).get(LoginActivity.Restore.class);
        AuthSessionManager sessions = AndroidSessions.get(this);
        findViewById(R.id.coreRetry).setOnClickListener(view -> restore.check(sessions));
        findViewById(R.id.coreLogin).setOnClickListener(view -> openLogin());
        findViewById(R.id.welcomeLogin).setOnClickListener(view ->
                startActivity(new Intent(this, LoginActivity.class)));
        findViewById(R.id.welcomeRegister).setOnClickListener(view ->
                register.launch(new Intent(this, RegisterActivity.class)));
        restore.state().observe(this, state -> {
            if (isFinishing() || isDestroyed()) return;
            switch (state) {
                case VERIFIED:
                    AuthSessionManager.Handle handle = restore.verified();
                    if (handle == null) {
                        openLogin();
                        return;
                    }
                    LoginActivity.acceptVerifiedSession(this, handle);
                    finish();
                    break;
                case LOGIN:
                    com.example.chatapp.core.push.PushCoordinator.get(this).clearTarget();
                    findViewById(R.id.coreChecking).setVisibility(View.GONE);
                    findViewById(R.id.coreRestoreError).setVisibility(View.GONE);
                    View welcome = findViewById(R.id.welcome);
                    if (savedInstanceState == null && welcome.getVisibility() != View.VISIBLE
                            && ValueAnimator.areAnimatorsEnabled()) {
                        findViewById(R.id.welcomeActions).startAnimation(
                                AnimationUtils.loadAnimation(this, R.anim.nexa_welcome));
                    }
                    getWindow().setBackgroundDrawableResource(R.color.luma_on_accent);
                    welcome.setVisibility(View.VISIBLE);
                    break;
                default:
                    boolean checking = state == SessionRestore.State.CHECKING;
                    findViewById(R.id.coreChecking).setVisibility(checking ? View.VISIBLE : View.GONE);
                    findViewById(R.id.coreRestoreError).setVisibility(checking ? View.GONE : View.VISIBLE);
            }
        });
        restore.check(sessions);
    }

    private void openLogin() {
        com.example.chatapp.core.push.PushCoordinator.get(this).clearTarget();
        startActivity(new Intent(this, LoginActivity.class));
        finish();
    }
}
