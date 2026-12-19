package com.example.chatapp.group;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.format.DateTimeParseException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class GroupInvite {
    private GroupInvite() {}

    static boolean validToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{1,64}");
    }

    static int hours(String input) {
        try {
            int value = Integer.parseInt(input);
            return value >= 1 && value <= 168 ? value : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    static String localExpiry(String timestamp) {
        OffsetDateTime time;
        try {
            time = OffsetDateTime.parse(timestamp);
        } catch (DateTimeParseException noOffset) {
            time = LocalDateTime.parse(timestamp).atOffset(ZoneOffset.UTC);
        }
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .format(time.atZoneSameInstant(ZoneId.systemDefault()));
    }

    static long joinedId(JSONObject detail, long me) throws JSONException {
        if (detail == null || me <= 0 || !"ACTIVE".equals(detail.getString("status"))) return 0;
        long id = detail.getLong("conversationId");
        if (id <= 0 || detail.getJSONObject("group").getLong("id") != id) return 0;
        JSONArray members = detail.getJSONArray("members");
        for (int i = 0; i < members.length(); i++) {
            if (members.getJSONObject(i).getLong("userId") == me) return id;
        }
        return 0;
    }
}
