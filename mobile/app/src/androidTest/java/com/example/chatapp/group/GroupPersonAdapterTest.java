package com.example.chatapp.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.ContextThemeWrapper;
import android.view.View;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class GroupPersonAdapterTest {
    @Test public void pickerDropsSelectionWhenFriendBecomesMember() throws Exception {
        JSONObject friend = new JSONObject().put("userId", 19).put("displayName", "Test")
                .put("relationship", "FRIEND");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_ChatApp);
            RecyclerView list = new RecyclerView(context);
            list.setLayoutManager(new LinearLayoutManager(context));
            GroupPersonAdapter adapter = new GroupPersonAdapter(null, 7, () -> {});
            list.setAdapter(adapter);
            adapter.submit(List.of(friend), 7, true, Set.of());
            layout(list);
            list.getChildAt(0).performClick();
            assertEquals(List.of(19L), adapter.selection());
            adapter.submit(List.of(friend), 7, true, Set.of(19L));
            layout(list);
            assertTrue(adapter.selection().isEmpty());
            assertFalse(list.getChildAt(0).findViewById(R.id.groupPersonCheck).isEnabled());
            assertEquals(View.GONE, list.getChildAt(0).findViewById(R.id.groupPersonRemoveButton).getVisibility());
        });
    }

    @Test public void removeOnlyTargetsFriendsOutsideMemberPicker() throws Exception {
        JSONObject friend = new JSONObject().put("userId", 19).put("displayName", "Test")
                .put("relationship", "FRIEND");
        JSONObject stranger = new JSONObject().put("userId", 23).put("displayName", "Test 2")
                .put("relationship", "NONE");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_ChatApp);
            RecyclerView list = new RecyclerView(context);
            list.setLayoutManager(new LinearLayoutManager(context));
            GroupPersonAdapter adapter = new GroupPersonAdapter(null, 7, () -> {});
            AtomicLong target = new AtomicLong();
            adapter.setOnUnfriend((id, name) -> target.set(id));
            list.setAdapter(adapter);
            adapter.submit(List.of(friend, stranger), 7, false, Set.of());
            layout(list);
            View remove = list.getChildAt(0).findViewById(R.id.groupPersonRemoveButton);
            assertEquals(View.VISIBLE, remove.getVisibility());
            assertEquals(View.GONE, list.getChildAt(1).findViewById(R.id.groupPersonRemoveButton).getVisibility());
            assertTrue(remove.performClick());
            assertEquals(19, target.get());
            adapter.lock(true);
            layout(list);
            assertFalse(list.getChildAt(0).findViewById(R.id.groupPersonRemoveButton).isEnabled());
            adapter.lock(false);
            adapter.submit(List.of(friend), 7, true, Set.of());
            layout(list);
            assertEquals(View.GONE, list.getChildAt(0).findViewById(R.id.groupPersonRemoveButton).getVisibility());
            assertTrue(list.getChildAt(0).findViewById(R.id.groupPersonCheck).isEnabled());
        });
    }

    @Test public void pickerEnforcesRemainingPlacesAndRestoresOnlyEligibleFriends() throws Exception {
        var friends = new java.util.ArrayList<JSONObject>();
        for (long id = 300; id < 556; id++) {
            friends.add(new JSONObject().put("userId", id).put("displayName", "Person " + id)
                    .put("relationship", "FRIEND"));
        }
        var state = new android.os.Bundle();
        state.putLong("people.owner", 7);
        state.putLongArray("people.selected", java.util.stream.LongStream.range(300, 556).toArray());
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var adapter = new GroupPersonAdapter(state, 7, () -> {});
            adapter.submit(friends, 7, true, Set.of());
            assertEquals(255, adapter.selection().size());
            assertTrue(adapter.full());
            var members = new java.util.HashSet<Long>();
            for (long id = 1; id <= 255; id++) members.add(id);
            adapter.submit(friends, 7, true, members);
            assertEquals(List.of(300L), adapter.selection());
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_ChatApp);
            RecyclerView list = new RecyclerView(context);
            list.setLayoutManager(new LinearLayoutManager(context));
            list.setAdapter(adapter);
            layout(list);
            assertFalse(list.getChildAt(1).findViewById(R.id.groupPersonCheck).isEnabled());
            list.getChildAt(0).performClick();
            layout(list);
            assertTrue(list.getChildAt(1).findViewById(R.id.groupPersonCheck).isEnabled());
            list.getChildAt(1).performClick();
            list.getChildAt(0).performClick();
            assertEquals(List.of(301L), adapter.selection());
            adapter.filter("300");
            assertTrue(adapter.full());
            adapter.remove(301L);
            assertFalse(adapter.full());
        });
    }

    private static void layout(RecyclerView list) {
        int size = View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY);
        list.measure(size, size);
        list.layout(0, 0, 1200, 1200);
    }
}
