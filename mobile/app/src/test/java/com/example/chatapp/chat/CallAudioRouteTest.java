package com.example.chatapp.chat;

import static android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
import static android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
import static android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
import static android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET;
import static com.example.chatapp.chat.DirectVoicePeer.routePriority;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CallAudioRouteTest {
    @Test public void switchingToSpeakerIgnoresOtherOutputs() {
        assertTrue(routePriority(false, TYPE_BUILTIN_SPEAKER, false) > 0);
        assertEquals(0, routePriority(false, TYPE_BUILTIN_EARPIECE, false));
        assertEquals(0, routePriority(false, TYPE_WIRED_HEADSET, true));
    }

    @Test public void switchingBackPrefersOriginalHeadset() {
        int earpiece = routePriority(true, TYPE_BUILTIN_EARPIECE, false);
        assertTrue(routePriority(true, TYPE_WIRED_HEADSET, true) > earpiece);
        assertTrue(routePriority(true, TYPE_BLUETOOTH_SCO, true) > earpiece);
    }

    @Test public void unpluggedHeadsetFallsBackToEarpieceThenAnotherOutput() {
        int other = routePriority(true, TYPE_BLUETOOTH_SCO, false);
        assertTrue(routePriority(true, TYPE_BUILTIN_EARPIECE, false) > other);
        assertTrue(other > 0);
    }

    @Test public void speakerAloneHasNoAlternative() {
        assertEquals(0, routePriority(true, TYPE_BUILTIN_SPEAKER, false));
    }
}
