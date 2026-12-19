package com.example.chatapp.core.navigation;

import android.content.Context;
import android.content.Intent;
import androidx.annotation.MainThread;
import com.example.chatapp.MainActivity;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.chat.ChatListActivity;
import com.example.chatapp.core.push.PushCoordinator;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.SessionManager;
import com.example.chatapp.core.storage.SessionManager.Session;
import com.example.chatapp.core.utils.Constants;
import java.util.function.Supplier;

/** Auth hands off a verified session here. Navigation and account changes run on the main thread. */
@MainThread
public final class NavigationHelper {
    private static final SessionManager sessions = new SessionManager();
    private static boolean chatOpened;

    private NavigationHelper() {}

    /**
     * Call after login or successful session restoration. Keep the returned handle for logout.
     * The supplier must be scoped to this login, thread-safe, memory-only and free of Activity
     * references. Refresh updates its backing value without reopening Chat.
     */
    public static Session onAuthenticated(Context context, long accountId, Supplier<String> accessToken) {
        Session previous = sessions.current();
        Session session = sessions.bind(accountId, accessToken);
        if (accessToken instanceof AuthSessionManager.Handle) {
            PushCoordinator.get(context).signedIn(session, (AuthSessionManager.Handle) accessToken);
        }
        if (session != previous) restartAtLauncher(context);
        return session;
    }

    /** Call when Auth ends or revokes this session, including failed restoration of an active session. */
    public static void onSignedOut(Context context, Session session) {
        if (sessions.clear(session)) {
            PushCoordinator.get(context).signedOut(session);
            restartAtLauncher(context);
        }
    }

    private static void restartAtLauncher(Context context) {
        chatOpened = false;
        ChatActivity.clearSession();
        context.startActivity(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    /** Only the launcher routes into the authenticated task. */
    public static boolean openChatIfSignedIn(Context launcher) {
        Session session = sessions.current();
        if (session == null) return false;
        if (session.get() == null) {
            if (sessions.clear(session)) {
                PushCoordinator.get(launcher).signedOut(session);
                chatOpened = false;
                ChatActivity.clearSession();
            }
            return false;
        }
        if (chatOpened) {
            // Reuse the current Chat session and its outbox on a later launch.
            launcher.startActivity(new Intent(launcher, ChatListActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } else {
            ChatActivity.open(launcher, Constants.BACKEND_ORIGIN, session.accountId, session);
            chatOpened = true;
        }
        return true;
    }
}
