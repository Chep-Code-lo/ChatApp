package com.example.chatapp.group;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class GroupMemberPolicyTest {
    @Test public void onlyOwnerCanManageOtherActiveMembers() {
        assertTrue(GroupMemberPolicy.canManageRole(true, 1, "OWNER", 2, "MEMBER"));
        assertTrue(GroupMemberPolicy.canManageRole(true, 1, "OWNER", 2, "ADMIN"));
        assertFalse(GroupMemberPolicy.canManageRole(true, 1, "OWNER", 1, "ADMIN"));
        assertFalse(GroupMemberPolicy.canManageRole(true, 1, "OWNER", 2, "OWNER"));
        assertFalse(GroupMemberPolicy.canManageRole(true, 1, "OWNER", 2, "UNKNOWN"));
        assertFalse(GroupMemberPolicy.canManageRole(false, 1, "OWNER", 2, "ADMIN"));
    }

    @Test public void previousOwnerAndMembersCannotChangeRoles() {
        assertFalse(GroupMemberPolicy.canManageRole(true, 1, "ADMIN", 2, "MEMBER"));
        assertFalse(GroupMemberPolicy.canManageRole(true, 1, "MEMBER", 2, "ADMIN"));
    }

    @Test public void onlyActiveManagersCanAdd() {
        assertTrue(GroupMemberPolicy.canAdd(true, "OWNER"));
        assertTrue(GroupMemberPolicy.canAdd(true, "ADMIN"));
        assertFalse(GroupMemberPolicy.canAdd(true, "MEMBER"));
        assertFalse(GroupMemberPolicy.canAdd(false, "OWNER"));
        assertFalse(GroupMemberPolicy.canAdd(true, null));
    }

    @Test public void ownerCanRemoveOtherAdminsAndMembers() {
        assertTrue(GroupMemberPolicy.canRemove(true, 1, "OWNER", 2, "ADMIN"));
        assertTrue(GroupMemberPolicy.canRemove(true, 1, "OWNER", 2, "MEMBER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "OWNER", 2, "OWNER"));
    }

    @Test public void adminCanOnlyRemoveMembersAndLosesAccessAfterDemotion() {
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "ADMIN", 2, "OWNER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "ADMIN", 2, "ADMIN"));
        assertTrue(GroupMemberPolicy.canRemove(true, 1, "ADMIN", 2, "MEMBER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "MEMBER", 2, "MEMBER"));
    }

    @Test public void closedSelfAndInvalidTargetsAreDenied() {
        assertFalse(GroupMemberPolicy.canRemove(false, 1, "OWNER", 2, "MEMBER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "OWNER", 1, "MEMBER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "OWNER", 0, "MEMBER"));
        assertFalse(GroupMemberPolicy.canRemove(true, 1, "OWNER", 2, "UNKNOWN"));
    }
}
