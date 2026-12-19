package com.example.chatapp.chat;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.webrtc.PeerConnection.IceServer;

/** ICE belongs to one media setup. Never persist the relay credentials or log the response. */
final class CallIceServers {
    // The backend gives both peers 30 seconds to finish setup after acceptance.
    private static final int SETUP_SECONDS = 30;

    private CallIceServers() {}

    static void fetch(Call request, long user, Consumer<List<IceServer>> result) {
        request.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                // OkHttp also marks a timed-out call as canceled. The controller discards
                // callbacks for explicit hangups by comparing the request identity.
                result.accept(List.of());
            }

            @Override public void onResponse(Call call, Response response) {
                List<IceServer> servers;
                try (response) {
                    if (response.code() != 200 || response.body() == null) throw invalid();
                    servers = parse(new JSONObject(response.body().string()), user, Instant.now().getEpochSecond());
                } catch (IOException | JSONException | RuntimeException invalid) {
                    servers = List.of();
                }
                result.accept(call.isCanceled() ? List.of() : servers);
            }
        });
    }

    static List<IceServer> parse(JSONObject root, long user, long now) throws IOException {
        JSONArray items = root == null ? null : root.optJSONArray("iceServers");
        if (items == null || items.length() == 0) throw invalid();
        List<IceServer> servers = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            JSONArray urls = item == null ? null : item.optJSONArray("urls");
            if (urls == null || urls.length() == 0) throw invalid();
            List<String> addresses = new ArrayList<>();
            for (int j = 0; j < urls.length(); j++) {
                addresses.add(text(urls.opt(j)));
            }
            IceServer.Builder builder = IceServer.builder(addresses);
            if (item.has("username") || item.has("credential")) {
                builder.setUsername(text(item.opt("username"))).setPassword(text(item.opt("credential")));
            }
            servers.add(builder.createIceServer());
        }
        if (!usable(servers, user, now)) throw invalid();
        return List.copyOf(servers);
    }

    static boolean usable(List<IceServer> servers, long user, long now) {
        if (user <= 0 || servers == null || servers.isEmpty()) return false;
        for (IceServer server : servers) {
            if (server == null || server.urls.isEmpty()) return false;
            for (String url : server.urls) {
                if (!validUrl(url)) return false;
                if (url.startsWith("turn:") || url.startsWith("turns:")) {
                    if (server.password == null || server.password.isBlank()
                            || !validLease(server.username, user, now)) return false;
                }
            }
        }
        return true;
    }

    private static boolean validLease(String username, long user, long now) {
        // IceController issues "<expiry epoch seconds>:<userId>". Do not assume a new 600s
        // lifetime when an existing configuration is passed through ChatActivity.open().
        if (username == null) return false;
        int separator = username.indexOf(':');
        if (separator < 1 || !Long.toString(user).equals(username.substring(separator + 1))) return false;
        try {
            long expiry = Long.parseLong(username.substring(0, separator));
            return expiry > now + SETUP_SECONDS;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static boolean validUrl(String url) {
        if (url == null) return false;
        boolean turn = url.startsWith("turn:") || url.startsWith("turns:");
        if (!turn && !url.startsWith("stun:") && !url.startsWith("stuns:")) return false;
        try {
            // STUN/TURN are opaque URIs. Parse only their authority and optional transport.
            URI uri = URI.create("ice://" + url.substring(url.indexOf(':') + 1));
            String query = uri.getRawQuery();
            return uri.getHost() != null && uri.getRawUserInfo() == null
                    && !uri.getRawAuthority().endsWith(":") && uri.getPort() != 0 && uri.getPort() <= 65535
                    && uri.getRawPath().isEmpty() && uri.getRawFragment() == null
                    && (query == null || (turn && ("transport=udp".equals(query) || "transport=tcp".equals(query))));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String text(Object value) throws IOException {
        if (!(value instanceof String) || ((String) value).isBlank()) throw invalid();
        return (String) value;
    }

    private static IOException invalid() {
        return new IOException("Invalid ICE configuration");
    }
}
