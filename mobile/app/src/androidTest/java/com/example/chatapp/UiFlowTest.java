package com.example.chatapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.core.utils.QuantityText;
import java.util.Locale;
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
                R.layout.chat_attachment_preview, R.layout.group_activity_detail,
                R.layout.group_activity_add_friend, R.layout.media_activity_picker,
                R.layout.media_activity_preview, R.layout.media_activity_file,
                R.layout.media_activity_call, R.layout.media_dialog_record
        };
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext();
            LayoutInflater inflater = LayoutInflater.from(context);
            FrameLayout parent = new FrameLayout(context);
            for (int layout : layouts) {
                assertNotNull(inflater.inflate(layout, parent, layout == R.layout.activity_main));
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

    @Test public void countsFollowTheSelectedLanguageAndKeepLongValues() {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(Locale.ENGLISH);
        Resources en = base.createConfigurationContext(config).getResources();
        assertEquals("1 new message", QuantityText.format(en, R.plurals.chat_unread_count, 1));
        assertEquals("2 new messages", QuantityText.format(en, R.plurals.chat_unread_count, 2));
        assertEquals("4294967297 new messages",
                QuantityText.format(en, R.plurals.chat_unread_count, 4294967297L));
        config.setLocale(Locale.forLanguageTag("vi"));
        Resources vi = base.createConfigurationContext(config).getResources();
        assertEquals("1 tin mới", QuantityText.format(vi, R.plurals.chat_unread_count, 1));
        assertEquals("2 tin mới", QuantityText.format(vi, R.plurals.chat_unread_count, 2));
    }

    @Test public void landscapeWelcomeAndMediaFitBelowToolbar() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
            for (int height : new int[]{360, 600}) {
                Configuration config = new Configuration(base.getResources().getConfiguration());
                config.orientation = Configuration.ORIENTATION_LANDSCAPE;
                config.smallestScreenWidthDp = config.screenHeightDp = height;
                config.screenWidthDp = 2 * height;
                Context context = new ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_ChatApp);
                LayoutInflater inflater = LayoutInflater.from(context);
                FrameLayout parent = new FrameLayout(context);
                inflater.inflate(R.layout.activity_main, parent, true);
                assertNotNull(parent.findViewById(R.id.welcomeLogin));
                assertNotNull(parent.findViewById(R.id.welcomeRegister));
                int pixels = Math.round(height * context.getResources().getDisplayMetrics().density);
                for (int layout : new int[]{R.layout.media_activity_call, R.layout.media_activity_preview}) {
                    android.view.ViewGroup screen = (android.view.ViewGroup) inflater.inflate(layout, parent, false);
                    screen.measure(View.MeasureSpec.makeMeasureSpec(pixels * 2, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(pixels, View.MeasureSpec.EXACTLY));
                    screen.layout(0, 0, pixels * 2, pixels);
                    View toolbar = screen.findViewById(R.id.mediaToolbar);
                    View body = screen.getChildAt(1);
                    assertEquals(toolbar.getBottom(), body.getTop());
                    assertEquals(pixels, body.getBottom());
                    assertTrue(body.getHeight() > 0);
                }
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
