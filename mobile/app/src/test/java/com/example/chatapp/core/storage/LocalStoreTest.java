package com.example.chatapp.core.storage;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LocalStoreTest {
    @Test public void newInstallationHasNoFakePeopleOrMessages() {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("luma_local_v3",Context.MODE_PRIVATE).edit().clear().commit();
        LocalStore store = new LocalStore(context);
        assertTrue(store.people().isEmpty());
        assertTrue(store.chats().isEmpty());
        assertFalse(store.isSignedIn());
        assertNull(store.ensureDirect("unknown"));
    }
    @Test public void sessionAndProfilePersistLocally() {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("luma_local_v3",Context.MODE_PRIVATE).edit().clear().commit();
        LocalStore store = new LocalStore(context);
        store.startSession("Người dùng mới", "user@example.com");
        store.updateProfile("Tên mới", "Tiểu sử mới");
        LocalStore restored = new LocalStore(context);
        assertTrue(restored.isSignedIn());
        assertEquals("Tên mới",restored.name());
        assertEquals("user@example.com",restored.email());
        assertNull(restored.createGroup("Nhóm",Collections.singletonList("not-in-contacts")));
        store.logout();
        assertFalse(new LocalStore(context).isSignedIn());
    }
}
