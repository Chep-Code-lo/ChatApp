package com.example.chatapp.common.push;

import java.util.List;
import java.util.Map;

/** Only identifiers and routing state may be persisted. Resolve private data and eligibility on each attempt. */
public interface PushHandler {
    enum Channel { CHAT, FRIEND, CALL }
    record Notice(Channel channel, Map<String, String> data, List<Long> recipients, String status) {
        public Notice {
            data = Map.copyOf(data);
            recipients = List.copyOf(recipients);
        }

        int ttl() { return channel == Channel.CALL ? 30 : 3600; }
        public long id(String field) { return Long.parseLong(data.get(field)); }
    }
    record Delivery(List<String> devices, Map<String, String> data, String priority) {}

    Channel channel();
    Delivery resolve(Notice notice);
}
