package com.example.chatapp.group;

import static org.junit.Assert.assertEquals;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class GroupInviteResponseTest {
    @Test public void joinRequiresActiveMembershipAndMatchingConversation() throws Exception {
        JSONObject group = new JSONObject().put("id", 45);
        JSONObject detail = new JSONObject().put("conversationId", 45).put("group", group)
                .put("status", "ACTIVE").put("members", new JSONArray().put(new JSONObject().put("userId", 7)));
        assertEquals(45, GroupInvite.joinedId(detail, 7));
        assertEquals(0, GroupInvite.joinedId(detail, 9));
        assertEquals(0, GroupInvite.joinedId(null, 7));
        group.put("id", 23);
        assertEquals(0, GroupInvite.joinedId(detail, 7));
        group.put("id", 45);
        assertEquals(0, GroupInvite.joinedId(detail.put("status", "CLOSED"), 7));
    }
}
