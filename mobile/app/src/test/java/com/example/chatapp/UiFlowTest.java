package com.example.chatapp;

import static org.junit.Assert.*;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import com.example.chatapp.core.storage.LocalStore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class UiFlowTest {
    @Test public void requiredLayoutsAndSharedResourcesArePresent() {
        Context ctx=ApplicationProvider.getApplicationContext();
        int[] layouts={R.layout.auth_activity_login,R.layout.auth_activity_register,R.layout.auth_activity_profile,
          R.layout.auth_activity_edit_profile,R.layout.chat_activity_list,R.layout.chat_activity_conversation,
          R.layout.chat_activity_search,R.layout.chat_item_message,R.layout.group_activity_list,
          R.layout.group_activity_create,R.layout.group_activity_conversation,R.layout.group_activity_detail,
          R.layout.group_activity_add_friend,R.layout.media_activity_picker,R.layout.media_activity_preview,
          R.layout.media_activity_file,R.layout.media_activity_call,R.layout.media_dialog_record};
        for(int layout:layouts)assertNotEquals(0,layout);
        assertNotEquals(0,R.color.luma_accent);
    }
    @Test public void noContactsAreSeededForNewUsers() {
        Context context=ApplicationProvider.getApplicationContext();
        assertTrue(LocalStore.get(context).people().isEmpty());
    }
}
