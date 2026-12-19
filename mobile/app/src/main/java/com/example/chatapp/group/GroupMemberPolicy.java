package com.example.chatapp.group;

final class GroupMemberPolicy {
    private GroupMemberPolicy() {}

    static boolean canManageRole(boolean active, long me, String role, long target, String targetRole) {
        return active && me > 0 && target > 0 && me != target && "OWNER".equals(role)
                && ("MEMBER".equals(targetRole) || "ADMIN".equals(targetRole));
    }

    static boolean canAdd(boolean active, String role) {
        return active && ("OWNER".equals(role) || "ADMIN".equals(role));
    }

    static boolean canRemove(boolean active, long me, String role, long target, String targetRole) {
        if (!canAdd(active, role) || me <= 0 || target <= 0 || me == target) return false;
        return "MEMBER".equals(targetRole) || ("OWNER".equals(role) && "ADMIN".equals(targetRole));
    }
}
