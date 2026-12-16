package com.example.chatapp.chat;

import android.content.Context;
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
    private PeerConnectionFactory factory;
    private PeerConnection connection;
    private AudioSource source;
    private AudioTrack track;
    private boolean remoteReady;
    private CallSignalPolicy signals;
    private boolean closed;

    DirectVoicePeer(Context context, Handler main, Events events, List<PeerConnection.IceServer> servers) {
        this.context = context;
        this.main = main;
        this.events = events;
        this.servers = List.copyOf(servers);
        this.audio = context.getSystemService(AudioManager.class);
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
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory();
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
            @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {}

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
                    if (connection != null && (state == PeerConnection.PeerConnectionState.CONNECTED
                            || state == PeerConnection.PeerConnectionState.FAILED)) {
                        events.media(state == PeerConnection.PeerConnectionState.CONNECTED);
                    }
                });
            }
        });
        if (connection == null) {
            throw new IllegalStateException("Cannot create voice connection");
        }
        previousAudioMode = audio.getMode();
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        usingAudio = true;
        source = factory.createAudioSource(new MediaConstraints());
        track = factory.createAudioTrack("direct-audio", source);
        connection.addTrack(track, List.of("direct-call"));
        if (caller) {
            connection.createOffer(created("OFFER"), new MediaConstraints());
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

    private static synchronized void initialize(Context context) {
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
        pendingIce.clear();
        remoteReady = false;
        try {
            disposeMedia();
        } finally {
            if (usingAudio) {
                usingAudio = false;
                audio.setMode(previousAudioMode);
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
            factory.dispose();
            factory = null;
        }
    }
}
