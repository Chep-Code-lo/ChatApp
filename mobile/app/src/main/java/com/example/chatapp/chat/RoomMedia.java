package com.example.chatapp.chat;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import org.webrtc.*;

/** One capture pipeline per device, shared by the participant connections. */
final class RoomMedia implements AutoCloseable {
    final PeerConnectionFactory factory;
    final AudioTrack microphone;
    final EglBase egl;
    VideoTrack video;
    private final AudioSource source;
    private final AudioManager audio;
    private final int previous;
    private final AudioDeviceInfo original;
    private VideoSource videoSource;
    private CameraVideoCapturer camera;
    private SurfaceTextureHelper helper;
    boolean front;
    private boolean closed;

    RoomMedia(Context context, boolean withVideo) {
        Context app = context.getApplicationContext();
        DirectVoicePeer.initialize(app);
        audio = app.getSystemService(AudioManager.class);
        previous = audio.getMode();
        original = audio.getCommunicationDevice();
        egl = withVideo ? EglBase.create() : null;
        var builder = PeerConnectionFactory.builder();
        if (withVideo) builder.setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(),true,true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()));
        factory = builder.createPeerConnectionFactory();
        source = factory.createAudioSource(new MediaConstraints());
        microphone = factory.createAudioTrack("room-mic",source);
        try {
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            if (withVideo) {
                if (original == null || original.getType()==AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) speaker(true);
                CameraEnumerator devices = Camera2Enumerator.isSupported(app)
                        ? new Camera2Enumerator(app) : new Camera1Enumerator(false);
                for (boolean preferFront : new boolean[]{true, false}) {
                    for (String name : devices.getDeviceNames()) {
                        if (devices.isFrontFacing(name) != preferFront) continue;
                        camera = devices.createCapturer(name, null);
                        if (camera != null) { front = preferFront; break; }
                    }
                    if (camera != null) break;
                }
                if (camera == null) throw new IllegalStateException("Camera unavailable");
                helper = SurfaceTextureHelper.create("room-camera",egl.getEglBaseContext());
                videoSource = factory.createVideoSource(false);
                camera.initialize(helper,app,videoSource.getCapturerObserver());
                video = factory.createVideoTrack("room-camera",videoSource);
                camera.startCapture(640,480,20);
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    void flip(Runnable update) {
        if (camera != null && video.enabled()) camera.switchCamera(new CameraVideoCapturer.CameraSwitchHandler() {
            @Override public void onCameraSwitchDone(boolean isFrontCamera) { front = isFrontCamera; update.run(); }
            @Override public void onCameraSwitchError(String error) { update.run(); }
        });
    }

    void toggleVideo() {
        if (camera == null) return;
        try {
            if (video.enabled()) {
                video.setEnabled(false);
                camera.stopCapture();
            } else {
                camera.startCapture(640,480,20);
                video.setEnabled(true);
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    boolean loud() {
        AudioDeviceInfo route = audio.getCommunicationDevice();
        return route != null && route.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
    }

    void speaker(boolean enable) {
        int type = enable ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER : AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
        for (var device : audio.getAvailableCommunicationDevices()) {
            if (!enable && original != null && device.getId() == original.getId()
                    && original.getType() != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                audio.setCommunicationDevice(device);
                return;
            }
        }
        for (var device : audio.getAvailableCommunicationDevices()) {
            if (device.getType() == type) { audio.setCommunicationDevice(device); return; }
        }
        if (!enable) audio.clearCommunicationDevice();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (camera != null) {
            try { camera.stopCapture(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            camera.dispose();
        }
        if (video != null) video.dispose();
        if (videoSource != null) videoSource.dispose();
        if (helper != null) helper.dispose();
        microphone.dispose();
        source.dispose();
        factory.dispose();
        if (egl != null) egl.release();
        audio.clearCommunicationDevice();
        audio.setMode(previous);
    }
}
