package com.example.chatapp.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class GroupRoleChangeTest {
    @Test public void managerRoleCanComeFromEitherPartOfVerifiedGroupDetail() throws Exception {
        JSONObject owner = detail("OWNER", "MEMBER");
        owner.remove("group");
        assertEquals("OWNER", GroupActivity.viewerRole(owner, 7));
        JSONObject admin = detail("ADMIN", "OWNER");
        admin.getJSONArray("members").getJSONObject(0).remove("role");
        assertEquals("ADMIN", GroupActivity.viewerRole(admin, 7));
        assertEquals("", GroupActivity.viewerRole(admin, 99));
    }

    @Test public void conflictingOrUnrelatedSummaryNeverGrantsManagement() throws Exception {
        JSONObject group = detail("MEMBER", "OWNER");
        assertEquals("MEMBER", GroupActivity.viewerRole(group, 7));
        group.getJSONObject("group").put("role", "OWNER");
        assertFalse(GroupMemberPolicy.canAdd(true, GroupActivity.viewerRole(group, 7)));
        group.getJSONObject("group").put("id", 43);
        assertFalse(GroupMemberPolicy.canAdd(true, GroupActivity.viewerRole(group, 9)));
    }

    @Test public void roleRequestsNeverAssignOwner() throws Exception {
        assertEquals("/groups/42/members/9/role", GroupRoleChange.PROMOTE.path(42, 9));
        assertEquals("ADMIN", GroupRoleChange.PROMOTE.body(9).getString("role"));
        assertEquals("MEMBER", GroupRoleChange.DEMOTE.body(9).getString("role"));
        assertEquals("/groups/42/ownership-transfer", GroupRoleChange.TRANSFER.path(42, 9));
        JSONObject body = GroupRoleChange.TRANSFER.body(9);
        assertEquals(9, body.getLong("newOwnerId"));
        assertFalse(body.has("role"));
    }

    @Test public void transferRequiresOneNewOwnerAndOldOwnerAsAdmin() throws Exception {
        assertTrue(GroupRoleChange.TRANSFER.confirmed(detail("ADMIN", "OWNER"), 42, 7, 9));
        assertFalse(GroupRoleChange.TRANSFER.confirmed(detail("OWNER", "OWNER"), 42, 7, 9));
        assertFalse(GroupRoleChange.TRANSFER.confirmed(detail("MEMBER", "OWNER"), 42, 7, 9));
        JSONObject extra = detail("ADMIN", "OWNER");
        extra.getJSONArray("members").put(new JSONObject().put("userId", 12).put("role", "OWNER"));
        assertFalse(GroupRoleChange.TRANSFER.confirmed(extra, 42, 7, 9));
    }

    @Test public void roleResponseMustMatchGroupTargetAndState() throws Exception {
        JSONObject result = detail("OWNER", "ADMIN");
        assertTrue(GroupRoleChange.PROMOTE.confirmed(result, 42, 7, 9));
        assertTrue(GroupRoleChange.DEMOTE.confirmed(detail("OWNER", "MEMBER"), 42, 7, 9));
        assertFalse(GroupRoleChange.DEMOTE.confirmed(result, 42, 7, 9));
        assertFalse(GroupRoleChange.PROMOTE.confirmed(result, 43, 7, 9));
        assertFalse(GroupRoleChange.PROMOTE.confirmed(result, 42, 7, 10));
        assertFalse(GroupRoleChange.PROMOTE.confirmed(result.put("status", "CLOSED"), 42, 7, 9));
    }

    private JSONObject detail(String self, String target) throws Exception {
        return new JSONObject().put("conversationId", 42).put("status", "ACTIVE")
                .put("group", new JSONObject().put("role", self))
                .put("members", new JSONArray()
                        .put(new JSONObject().put("userId", 7).put("role", self))
                        .put(new JSONObject().put("userId", 9).put("role", target)));
    }
}
