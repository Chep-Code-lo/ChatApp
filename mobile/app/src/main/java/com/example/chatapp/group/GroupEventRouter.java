package com.example.chatapp.group;

import org.json.JSONObject;

/** Main-thread consumer for one screen. REST remains authoritative for permissions. */
final class GroupEventRouter {
    enum Screen { GROUPS, CONTACTS, REQUESTS, CREATE, DETAIL, ADD_MEMBERS }
    enum Action { IGNORE, REFRESH, CLOSE }

    static Action route(Screen screen, long me, long group, String type, JSONObject data) {
        if (me <= 0 || type == null || data == null) return Action.IGNORE;
        boolean friends = screen == Screen.CONTACTS || screen == Screen.CREATE || screen == Screen.ADD_MEMBERS;
        switch (type) {
            case "friend.request.created":
                if (data.optLong("requestId") <= 0) return Action.IGNORE;
                return screen == Screen.CONTACTS || screen == Screen.REQUESTS ? Action.REFRESH : Action.IGNORE;
            case "friend.request.updated":
                if (data.optLong("requestId") <= 0) return Action.IGNORE;
                return screen == Screen.REQUESTS || screen == Screen.CONTACTS
                        || (friends && "ACCEPTED".equals(data.optString("status"))) ? Action.REFRESH : Action.IGNORE;
            case "friend.removed":
                return friends && data.optLong("userId") > 0 ? Action.REFRESH : Action.IGNORE;
            default:
                break;
        }

        long id = data.optLong("conversationId");
        boolean list = screen == Screen.GROUPS;
        boolean groupScreen = screen == Screen.DETAIL || screen == Screen.ADD_MEMBERS;
        if (id <= 0 || (!list && (!groupScreen || group != id))) return Action.IGNORE;
        switch (type) {
            case "conversation.read":
                return list && data.optLong("userId") == me ? Action.REFRESH : Action.IGNORE;
            case "group.updated":
                if (!list && "CLOSED".equals(data.optString("status"))) return Action.CLOSE;
                return Action.REFRESH;
            case "group.member.removed":
                if (data.optLong("userId") <= 0) return Action.IGNORE;
                if (!list && data.optLong("userId") == me) return Action.CLOSE;
                return Action.REFRESH;
            case "group.member.role.updated":
                if (data.optLong("userId") <= 0) return Action.IGNORE;
                return Action.REFRESH;
            case "group.member.added":
                return Action.REFRESH;
            case "conversation.updated":
                if (!"GROUP".equals(data.optString("type"))) return Action.IGNORE;
                return list ? Action.REFRESH : Action.IGNORE;
            default:
                return Action.IGNORE;
        }
    }
}
