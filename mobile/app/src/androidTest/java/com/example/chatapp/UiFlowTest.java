package com.example.chatapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class UiFlowTest {
    @Test
    public void requiredLayoutsInflateWithTheAppTheme() {
        int[] layouts = {
                R.layout.activity_main, R.layout.auth_activity_settings, R.layout.auth_activity_change_password,
                R.layout.auth_activity_forgot_password, R.layout.auth_activity_reset_password, R.layout.auth_activity_otp,
                R.layout.chat_activity_calls, R.layout.chat_item_contact, R.layout.chat_item_conversation,
                R.layout.group_activity_requests, R.layout.group_item_card, R.layout.group_item_person,
                R.layout.auth_activity_login, R.layout.auth_activity_register,
                R.layout.auth_activity_profile, R.layout.auth_activity_edit_profile,
                R.layout.chat_activity_list, R.layout.chat_activity_conversation,
                R.layout.chat_activity_search, R.layout.chat_item_message,
                R.layout.group_activity_list, R.layout.group_activity_create,
                R.layout.group_activity_conversation, R.layout.group_activity_detail,
                R.layout.group_activity_add_friend, R.layout.media_activity_picker,
                R.layout.media_activity_preview, R.layout.media_activity_file,
                R.layout.media_activity_call, R.layout.media_dialog_record
        };
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext();
            LayoutInflater inflater = LayoutInflater.from(context);
            FrameLayout parent = new FrameLayout(context);
            for (int layout : layouts) {
                assertNotNull(inflater.inflate(layout, parent, false));
            }
            assertTrue(Color.alpha(context.getColor(R.color.luma_accent)) > 0);
        });
    }

    @Test
    public void initialScreensHaveNoSampleContactsMessagesOrProfile() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext();
            assertEmptyList(context, R.layout.group_activity_add_friend, R.id.groupFriendRecycler);
            assertEmptyList(context, R.layout.group_activity_list, R.id.groupListRecycler);
            assertEmptyList(context, R.layout.chat_activity_calls, R.id.callPeople);
            assertEmptyList(context, R.layout.chat_activity_list, R.id.chatSearchList);
            assertEmptyList(context, R.layout.chat_activity_conversation, R.id.chatMessagesList);

            View profile = LayoutInflater.from(context).inflate(
                    R.layout.auth_activity_profile, new FrameLayout(context), false);
            for (int field : new int[]{R.id.authAvatarInitials, R.id.authProfileName,
                    R.id.authProfileEmail, R.id.authProfileBio}) {
                assertEquals(0, profile.<TextView>findViewById(field).length());
            }
        });
    }

    private static void assertEmptyList(Context context, int layout, int id) {
        View root = LayoutInflater.from(context).inflate(layout, new FrameLayout(context), false);
        RecyclerView list = root.findViewById(id);
        assertEquals(0, list.getChildCount());
        assertTrue(list.getAdapter() == null || list.getAdapter().getItemCount() == 0);
    }

    private static Context themedContext() {
        return new ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext(),
                R.style.Theme_ChatApp);
    }
}
