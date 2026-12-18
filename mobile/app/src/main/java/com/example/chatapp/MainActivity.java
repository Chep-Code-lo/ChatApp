package com.example.chatapp;

import android.os.Bundle;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.chatapp.core.navigation.NavigationHelper;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!isTaskRoot() || NavigationHelper.openChatIfSignedIn(this)) {
            finish();
            return;
        }

        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_main);
        boolean light = !getResources().getConfiguration().isNightModeActive();
        var bars = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(light);
        bars.setAppearanceLightNavigationBars(light);

        // LoginActivity has no authentication handler yet. Do not collect credentials here.
        findViewById(R.id.authEmailLayout).setEnabled(false);
        findViewById(R.id.authPasswordLayout).setEnabled(false);
        for (int id : new int[]{R.id.authLoginButton, R.id.authRegisterButton}) {
            View button = findViewById(id);
            button.setEnabled(false);
            button.setAlpha(0.5f);
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
    }
}
