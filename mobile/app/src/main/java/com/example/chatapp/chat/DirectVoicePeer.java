package com.example.chatapp.chat;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

final class DirectVoicePeer implements AutoCloseable {
    interface Events {
        void signal(String kind, String payload);
        void media(boolean connected);
        void audioChanged();
        default void video(org.webrtc.VideoTrack track) {}
    }

    private static boolean initialized;
    private final Context context;
    private final Handler main;
    private final Events events;
    private final List<PeerConnection.IceServer> servers;
    private final List<IceCandidate> pendingIce = new ArrayList<>();
    private final AudioManager audio;
    private int previousAudioMode;
    private boolean usingAudio;
    private boolean routeListenerRegistered;
    private boolean selectedRoute;
    private AudioDeviceInfo returnRoute;
    private final AudioManager.OnCommunicationDeviceChangedListener routeChanged = device -> routeChanged();
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { routeChanged(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { routeChanged(); }
    };
    private PeerConnectionFactory sharedFactory;
    private AudioTrack sharedAudio;
    private org.webrtc.VideoTrack sharedVideo;
    private PeerConnectionFactory factory;
    private PeerConnection connection;
    private AudioSource source;
    private AudioTrack track;
    private boolean remoteReady;
    private CallSignalPolicy signals;
    private boolean closed;
    private final Runnable mediaTimeout = this::connectionLost;

    private void connectionLost() {
        if (!closed && connection != null) events.media(false);
    }

    DirectVoicePeer(Context context, Handler main, Events events, List<PeerConnection.IceServer> servers) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.events = events;
        this.servers = List.copyOf(servers);
        this.audio = this.context.getSystemService(AudioManager.class);
    }

    // Borrowed tracks outlive individual links. Only the room owns their capture pipeline.
    void open(boolean caller, PeerConnectionFactory owner, AudioTrack audio, org.webrtc.VideoTrack video) {
        if (closed || connection != null) return;
        sharedFactory = owner;
        sharedAudio = audio;
        sharedVideo = video;
        open(caller);
    }

    void open(boolean caller) {
        if (closed || connection != null) {
            return;
        }
        signals = new CallSignalPolicy(caller);
        try {
            openConnection(caller);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private void openConnection(boolean caller) {
        initialize(context);
        factory = sharedFactory == null ? PeerConnectionFactory.builder().createPeerConnectionFactory() : sharedFactory;
        var configuration = new PeerConnection.RTCConfiguration(servers);
        configuration.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        connection = factory.createPeerConnection(configuration, new PeerConnection.Observer() {
            @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
            @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {}
            @Override public void onIceConnectionReceivingChange(boolean receiving) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}
            @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
            @Override public void onAddStream(MediaStream stream) {}
            @Override public void onRemoveStream(MediaStream stream) {}
            @Override public void onDataChannel(DataChannel dataChannel) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {
                if (sharedFactory != null && receiver.track() instanceof org.webrtc.VideoTrack) {
                    org.webrtc.VideoTrack video = (org.webrtc.VideoTrack) receiver.track();
                    main.post(() -> { if (!closed && connection != null) events.video(video); });
                }
            }

            @Override
            public void onIceCandidate(IceCandidate candidate) {
                main.post(() -> {
                    if (connection != null) {
                        try {
                            events.signal("ICE", ChatData.object("mid", candidate.sdpMid, "line",
                                    candidate.sdpMLineIndex, "candidate", candidate.sdp).toString());
                        } catch (Exception failure) {
                            events.media(false);
                        }
                    }
                });
            }

            @Override
            public void onConnectionChange(PeerConnection.PeerConnectionState state) {
                main.post(() -> {
                    if (connection == null || closed) return;
                    if (state == PeerConnection.PeerConnectionState.DISCONNECTED) {
                        // Allow ICE to recover from a temporary network handover.
                        if (!main.hasCallbacks(mediaTimeout)) main.postDelayed(mediaTimeout, 30_000);
                    } else if (state == PeerConnection.PeerConnectionState.CONNECTED
                            || state == PeerConnection.PeerConnectionState.FAILED) {
                        main.removeCallbacks(mediaTimeout);
                        events.media(state == PeerConnection.PeerConnectionState.CONNECTED);
                    }
                });
            }
        });
        if (connection == null) {
            throw new IllegalStateException("Cannot create voice connection");
        }
        if (sharedFactory != null) {
            if (sharedAudio != null) connection.addTrack(sharedAudio, List.of("room"));
            if (sharedVideo != null) connection.addTrack(sharedVideo, List.of("room"));
            if (caller) connection.createOffer(created("OFFER"), new MediaConstraints());
            return;
        }
        previousAudioMode = audio.getMode();
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        usingAudio = true;
        audio.addOnCommunicationDeviceChangedListener(main::post, routeChanged);
        routeListenerRegistered = true;
        audio.registerAudioDeviceCallback(devices, main);
        source = factory.createAudioSource(new MediaConstraints());
        track = factory.createAudioTrack("direct-audio", source);
        connection.addTrack(track, List.of("direct-call"));
        if (caller) {
            connection.createOffer(created("OFFER"), new MediaConstraints());
        }
    }

    boolean microphoneEnabled() {
        return !closed && track != null && track.enabled();
    }

    boolean toggleMicrophone() {
        // Mute only the outgoing WebRTC track, never the device-wide microphone.
        if (closed || track == null) return false;
        boolean enable = !track.enabled();
        return track.setEnabled(enable) && track.enabled() == enable;
    }

    private void routeChanged() {
        if (!closed && usingAudio) events.audioChanged();
    }

    private AudioDeviceInfo route() {
        if (!usingAudio || closed) return null;
        try {
            return audio.getCommunicationDevice();
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    boolean speakerEnabled() {
        AudioDeviceInfo current = route();
        return current != null && current.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
    }

    boolean earpieceEnabled() {
        AudioDeviceInfo current = route();
        return current != null && current.getType() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
    }

    private AudioDeviceInfo alternative(AudioDeviceInfo current) {
        if (current == null) return null;
        boolean loud = current.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
        AudioDeviceInfo other = null;
        int best = 0;
        for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
            boolean previous = returnRoute != null && device.getId() == returnRoute.getId();
            int priority = routePriority(loud, device.getType(), previous);
            if (priority > best) {
                best = priority;
                other = device;
            }
        }
        return other;
    }

    // Return to the original headset if still connected, otherwise prefer the earpiece.
    static int routePriority(boolean loud, int candidate, boolean previous) {
        if (candidate == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return loud ? 0 : 1;
        if (!loud) return 0;
        if (previous) return 3;
        return candidate == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ? 2 : 1;
    }

    boolean canSwitchSpeaker() {
        try {
            return alternative(route()) != null;
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    boolean toggleSpeaker() {
        try {
            AudioDeviceInfo current = route();
            AudioDeviceInfo next = alternative(current);
            if (next == null || !audio.setCommunicationDevice(next)) return false;
            if (next.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) returnRoute = current;
            selectedRoute = true;
            return true;
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    void recoverRoomMedia(boolean initiator) {
        if (connection == null || closed) return;
        signals = new CallSignalPolicy(initiator);
        remoteReady = false;
        pendingIce.clear();
        if (initiator) {
            MediaConstraints constraints = new MediaConstraints();
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("IceRestart", "true"));
            try {
                connection.createOffer(created("OFFER"), constraints);
            } catch (RuntimeException failed) {
                events.media(false);
            }
        }
    }

    void receive(String kind, String payload) {
        if (connection == null || !signals.accept(kind, payload)) {
            return;
        }
        try {
            switch (kind) {
                case "ICE":
                    JSONObject data = new JSONObject(payload);
                    IceCandidate candidate = new IceCandidate(data.optString("mid"), data.getInt("line"),
                            data.getString("candidate"));
                    if (remoteReady) {
                        connection.addIceCandidate(candidate);
                    } else if (pendingIce.size() < CallSignalPolicy.MAX_PENDING) {
                        pendingIce.add(candidate);
                    }
                    break;
                case "OFFER":
                case "ANSWER":
                    boolean offer = "OFFER".equals(kind);
                    connection.setRemoteDescription(new SdpCallbacks() {
                        @Override public void onSetSuccess() {
                            main.post(() -> {
                                if (connection == null) {
                                    return;
                                }
                                remoteReady = true;
                                pendingIce.forEach(connection::addIceCandidate);
                                pendingIce.clear();
                                if (offer) {
                                    connection.createAnswer(created("ANSWER"), new MediaConstraints());
                                }
                            });
                        }
                    }, new SessionDescription(offer ? SessionDescription.Type.OFFER : SessionDescription.Type.ANSWER,
                            payload));
                    break;
                default:
                    break;
            }
        } catch (Exception failure) {
            events.media(false);
        }
    }

    private SdpObserver created(String kind) {
        return new SdpCallbacks() {
            @Override
            public void onCreateSuccess(SessionDescription description) {
                main.post(() -> {
                    if (connection != null) {
                        connection.setLocalDescription(new SdpCallbacks() {
                            @Override public void onSetSuccess() {
                                main.post(() -> {
                                    if (connection != null) {
                                        events.signal(kind, description.description);
                                    }
                                });
                            }
                        }, description);
                    }
                });
            }
        };
    }

    private class SdpCallbacks implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription description) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String error) { reportFailure(); }
        @Override public void onSetFailure(String error) { reportFailure(); }
    }

    private void reportFailure() {
        main.post(() -> {
            if (!closed && connection != null) {
                events.media(false);
            }
        });
    }

    static synchronized void initialize(Context context) {
        if (!initialized) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(context.getApplicationContext()).createInitializationOptions());
            initialized = true;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        main.removeCallbacks(mediaTimeout);
        pendingIce.clear();
        remoteReady = false;
        try {
            disposeMedia();
        } finally {
            if (usingAudio) {
                usingAudio = false;
                try {
                    audio.unregisterAudioDeviceCallback(devices);
                    if (routeListenerRegistered) audio.removeOnCommunicationDeviceChangedListener(routeChanged);
                    if (selectedRoute) audio.clearCommunicationDevice();
                } finally {
                    audio.setMode(previousAudioMode);
                }
            }
        }
    }

    private void disposeMedia() {
        if (connection != null) {
            PeerConnection current = connection;
            connection = null;
            current.dispose();
        }
        if (track != null) {
            track.dispose();
            track = null;
        }
        if (source != null) {
            source.dispose();
            source = null;
        }
        if (factory != null) {
            if (sharedFactory == null) factory.dispose();
            factory = null;
        }
    }
}
