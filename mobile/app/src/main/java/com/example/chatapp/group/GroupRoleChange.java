package com.example.chatapp.group;

import com.example.chatapp.R;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

enum GroupRoleChange {
    PROMOTE("ADMIN", R.string.group_promote, R.string.group_promote_confirm),
    DEMOTE("MEMBER", R.string.group_demote, R.string.group_demote_confirm),
    TRANSFER("OWNER", R.string.group_transfer, R.string.group_transfer_confirm);

    final String role;
    final int label, message;

    GroupRoleChange(String role, int label, int message) {
        this.role = role;
        this.label = label;
        this.message = message;
    }

    String path(long group, long target) {
        if (group <= 0 || target <= 0) throw new IllegalArgumentException("Invalid group or member");
        return "/groups/" + group + (this == TRANSFER
                ? "/ownership-transfer" : "/members/" + target + "/role");
    }

    JSONObject body(long target) throws JSONException {
        if (target <= 0) throw new IllegalArgumentException("Invalid member");
        return this == TRANSFER ? new JSONObject().put("newOwnerId", target)
                : new JSONObject().put("role", role);
    }

    boolean confirmed(JSONObject detail, long group, long me, long target) throws JSONException {
        if (detail == null || detail.getLong("conversationId") != group || me == target
                || !"ACTIVE".equals(detail.getString("status"))) return false;
        String expectedSelf = this == TRANSFER ? "ADMIN" : "OWNER";
        if (!expectedSelf.equals(detail.getJSONObject("group").getString("role"))) return false;
        JSONArray members = detail.getJSONArray("members");
        boolean selfFound = false, targetFound = false;
        int owners = 0;
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.getJSONObject(i);
            long user = member.getLong("userId");
            String actual = member.getString("role");
            if ("OWNER".equals(actual)) owners++;
            if (user == me) selfFound = expectedSelf.equals(actual);
            if (user == target) targetFound = role.equals(actual);
        }
        return selfFound && targetFound && owners == 1;
    }
}
