package com.example.chatapp.chat;

import static org.junit.Assert.*;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.webrtc.*;

/** Local WebRTC loopback. No physical capture, backend, STUN or TURN. */
@RunWith(AndroidJUnit4.class)
public class RoomVideoTest {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean failed = new AtomicBoolean();

    private final class Endpoint implements DirectVoicePeer.Events {
        final CountDownLatch frameReceived = new CountDownLatch(1);
        final DirectVoicePeer peer = new DirectVoicePeer(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),main,this,List.of());
        Endpoint other;
        VideoTrack remote;
        final VideoSink sink = frame -> {
            if (frame.getBuffer().getWidth() == 160 && frame.getBuffer().getHeight() == 120)
                frameReceived.countDown();
        };
        @Override public void signal(String kind, String payload) {
            other.peer.receive(kind,payload);
        }
        @Override public void video(VideoTrack track) {
            remote = track;
            remote.addSink(sink);
        }
        @Override public void media(boolean connected) {
            if (!connected) failed.set(true);
        }
        @Override public void audioChanged() {}
        void close() {
            if (remote != null) remote.removeSink(sink);
            peer.close();
        }
    }

    @Test public void loopbackExchangesAndDecodesVideoInBothDirections() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        DirectVoicePeer.initialize(instrumentation.getTargetContext());
        PeerConnectionFactory.Options options = new PeerConnectionFactory.Options();
        options.disableNetworkMonitor = true;
        options.networkIgnoreMask = 0;
        PeerConnectionFactory factory = PeerConnectionFactory.builder().setOptions(options)
                .setVideoEncoderFactory(new SoftwareVideoEncoderFactory())
                .setVideoDecoderFactory(new SoftwareVideoDecoderFactory()).createPeerConnectionFactory();
        VideoSource source = factory.createVideoSource(false);
        VideoTrack local = factory.createVideoTrack("room-camera",source);
        Endpoint left = new Endpoint(), right = new Endpoint();
        left.other = right;
        right.other = left;
        CapturerObserver observer = source.getCapturerObserver();
        try {
            observer.onCapturerStarted(true);
            instrumentation.runOnMainSync(() -> {
                right.peer.open(false,factory,null,local);
                left.peer.open(true,factory,null,local);
            });
            long until = SystemClock.elapsedRealtime()+20_000;
            while (!failed.get() && SystemClock.elapsedRealtime()<until
                    && (left.frameReceived.getCount()+right.frameReceived.getCount()>0)) {
                JavaI420Buffer buffer = JavaI420Buffer.allocate(160,120);
                fill(buffer.getDataY(),100);
                fill(buffer.getDataU(),128);
                fill(buffer.getDataV(),128);
                VideoFrame frame = new VideoFrame(buffer,0,System.nanoTime());
                try { observer.onFrameCaptured(frame); } finally { frame.release(); }
                SystemClock.sleep(80);
            }
            assertFalse("WebRTC negotiation failed",failed.get());
            assertTrue("No decoded frame on caller",left.frameReceived.await(1,TimeUnit.SECONDS));
            assertTrue("No decoded frame on receiver",right.frameReceived.await(1,TimeUnit.SECONDS));
        } finally {
            observer.onCapturerStopped();
            instrumentation.runOnMainSync(() -> {
                left.close();
                right.close();
            });
            local.dispose();
            source.dispose();
            factory.dispose();
        }
    }

    private static void fill(ByteBuffer data, int value) {
        while (data.hasRemaining()) data.put((byte)value);
    }
}
