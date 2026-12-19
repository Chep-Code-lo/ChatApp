package com.example.chatapp;

import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.core.navigation.NavigationHelper;

// Keep the launcher as the task root while the user is signed out.
public class MainActivity extends LoginActivity {
    @Override
    protected boolean shouldShowLogin() {
        return isTaskRoot() && !NavigationHelper.openChatIfSignedIn(this);
    }
}
