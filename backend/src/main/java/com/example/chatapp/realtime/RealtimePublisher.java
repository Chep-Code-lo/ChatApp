package com.example.chatapp.realtime;

import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.security.CurrentUser;
import java.util.Collection;

public interface RealtimePublisher {
    void publishToUsers(Collection<Long> recipients, RealtimeEvent<?> event);
    void publishToSession(CurrentUser recipient, RealtimeEvent<?> event);
    boolean online(CurrentUser session);
}
