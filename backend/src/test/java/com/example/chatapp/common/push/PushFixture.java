package com.example.chatapp.common.push;

import static org.mockito.Mockito.*;

import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.config.StorageProperties;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

public abstract class PushFixture {
    @TempDir protected Path root;
    protected final FcmClient fcm = mock(FcmClient.class);
    protected final UserDeviceRepository devices = mock(UserDeviceRepository.class);
    protected final PushProperties config = new PushProperties(3000, 4000, 5000, 2, 2, 1, 1, 1, 32, 3);
    protected PushQueue queue;
    protected PushDispatcher dispatcher;

    @BeforeEach protected void prepareQueue() throws Exception {
        when(fcm.enabled()).thenReturn(true);
        when(fcm.send(anyString(), anyMap(), anyMap())).thenReturn(new FcmClient.Result(FcmClient.Outcome.SENT, 0));
        reopen();
    }

    protected void reopen() throws IOException {
        queue = new PushQueue(new StorageProperties(root), config, JsonMapper.builder().build(), fcm);
    }

    protected void start(PushHandler handler) {
        dispatcher = new PushDispatcher(queue, fcm, devices, config, List.of(handler));
    }

    @AfterEach protected void closeQueue() throws IOException {
        if (dispatcher != null) dispatcher.close();
        queue.close();
    }
}
