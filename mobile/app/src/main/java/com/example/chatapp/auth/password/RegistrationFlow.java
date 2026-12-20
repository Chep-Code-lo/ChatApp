package com.example.chatapp.auth.password;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.utils.Constants;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

// One request per screen. Rotation reattaches the observer without submitting again.
public final class RegistrationFlow extends ViewModel {
    private static final OkHttpClient HTTP = ApiClient.HTTP.newBuilder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(20, TimeUnit.SECONDS).build();
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    enum Action {
        REGISTER("register"), VERIFY("otp/verify"), RESEND("otp/resend"),
        FORGOT("password/forgot"), RESET("password/reset");
        final String path;
        Action(String path) { this.path = path; }

        JSONObject payload(String id, String code) throws JSONException {
            JSONObject body = new JSONObject().put("challengeId", id);
            if (this == VERIFY) body.put("code", code);
            return body;
        }

        static JSONObject registration(String name, String phone, String email, String password)
                throws JSONException {
            return new JSONObject().put("displayName", name.strip()).put("phoneNumber", phone.strip())
                    .put("email", email.strip()).put("password", password);
        }
    }

    public static final class Reply {
        final Action action;
        public final OtpChallenge challenge;
        public final int message;
        public final long retryAt;
        final String resetToken;

        private Reply(Action action, OtpChallenge challenge, int message, long retryAt, String token) {
            this.action = action;
            this.challenge = challenge;
            this.message = message;
            this.retryAt = retryAt;
            this.resetToken = token;
        }

        static Reply error(Action action, int message) {
            return new Reply(action, null, message, 0, null);
        }

        static Reply parse(Action action, OtpChallenge current, int http, String body,
                           String retry, long now) {
            try {
                if (action == Action.FORGOT && http == 202) {
                    JSONObject data = new JSONObject(body);
                    if (!"RESET_PASSWORD".equals(data.get("purpose"))) throw new IllegalArgumentException();
                    return new Reply(action, OtpChallenge.issued(data.getString("challengeId"),
                            "RESET_PASSWORD", now), 0, 0, null);
                }
                if (action == Action.RESET && http == 204)
                    return new Reply(action, null, 0, 0, null);
                if (action == Action.REGISTER && http == 201) {
                    JSONObject data = new JSONObject(body);
                    if (!"REGISTER".equals(data.get("purpose"))) throw new IllegalArgumentException();
                    Object delay = data.get("resendAfterSeconds");
                    if (!(delay instanceof Integer)) throw new IllegalArgumentException();
                    long expires = Instant.parse(data.getString("expiresAt")).toEpochMilli();
                    OtpChallenge next = OtpChallenge.registered(data.getString("challengeId"),
                            expires, now, (Integer) delay);
                    if (next.expired(now)) return error(action, R.string.auth_otp_expired);
                    return new Reply(action, next, 0, 0, null);
                }
                if (action == Action.RESEND && http == 204) {
                    return new Reply(action, current.afterResend(now), 0, 0, null);
                }
                if (action == Action.VERIFY && http == 200) {
                    String token = null;
                    if (current.purpose == OtpChallenge.Purpose.REGISTER) {
                        if (!body.isBlank()) throw new IllegalArgumentException();
                    } else {
                        Object value = new JSONObject(body).get("resetToken");
                        if (!(value instanceof String) || ((String) value).isBlank())
                            throw new IllegalArgumentException();
                        token = (String) value;
                    }
                    return new Reply(action, current, 0, 0, token);
                }
                if (action == Action.REGISTER && http == 409) return error(action, R.string.auth_register_conflict);
                if (http == 503) return error(action, R.string.auth_register_service);
                if (http == 400 || http == 429) {
                    String code = "";
                    try { code = new JSONObject(body).getJSONObject("error").getString("code"); }
                    catch (JSONException ignored) { /* Retry-After can also come from a proxy. */ }
                    if ("OTP_ATTEMPTS_EXCEEDED".equals(code)) return error(action, R.string.auth_otp_locked);
                    if (http == 429) {
                        int seconds = 0;
                        try { seconds = Math.max(0, Integer.parseInt(retry == null ? "" : retry.trim())); }
                        catch (NumberFormatException ignored) { }
                        return new Reply(action, null, R.string.auth_request_limit,
                                seconds == 0 ? 0 : now + seconds * 1000L, null);
                    }
                    if ("OTP_EXPIRED".equals(code)) return error(action, R.string.auth_otp_expired);
                    if ("OTP_INVALID".equals(code)) return error(action, R.string.auth_otp_wrong);
                    return error(action, R.string.auth_register_validation);
                }
            } catch (JSONException | IllegalArgumentException | java.time.DateTimeException | ArithmeticException ex) {
                return error(action, R.string.auth_request_invalid);
            }
            return error(action, R.string.auth_request_invalid);
        }
    }

    private final MutableLiveData<Reply> result = new MutableLiveData<>();
    private Call pending;
    public LiveData<Reply> result() { return result; }
    public boolean busy() { return pending != null; }
    public void consume() {
        pending = null;
        result.setValue(null);
    }

    public void register(String name, String phone, String email, String password) {
        try {
            send(Action.REGISTER, null, Action.registration(name, phone, email, password));
        } catch (JSONException invalid) {
            result.setValue(Reply.error(Action.REGISTER, R.string.auth_register_validation));
        }
    }

    void forgot(String phone) {
        try {
            send(Action.FORGOT, null, new JSONObject().put("phoneNumber", phone.strip()));
        } catch (JSONException invalid) {
            result.setValue(Reply.error(Action.FORGOT, R.string.auth_phone_invalid));
        }
    }

    void reset(String token, String password) {
        try {
            send(Action.RESET, null, new JSONObject().put("resetToken", token).put("newPassword", password));
        } catch (JSONException invalid) {
            result.setValue(Reply.error(Action.RESET, R.string.auth_reset_expired));
        }
    }

    void otp(OtpChallenge challenge, String code) {
        Action action = code == null ? Action.RESEND : Action.VERIFY;
        try {
            send(action, challenge, action.payload(challenge.id, code));
        } catch (JSONException invalid) {
            result.setValue(Reply.error(action, R.string.auth_otp_invalid));
        }
    }

    private void send(Action action, OtpChallenge challenge, JSONObject body) {
        if (busy()) return;
        Request request = new Request.Builder()
                .url(Constants.BACKEND_ORIGIN.resolve("/api/v1/auth/" + action.path).toString())
                .post(RequestBody.create(body.toString(), JSON)).build();
        pending = HTTP.newCall(request);
        pending.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                result.postValue(Reply.error(action, R.string.auth_request_network));
            }

            @Override public void onResponse(Call call, Response response) {
                try (Response received = response) {
                    String json = received.body() == null ? "" : received.body().string();
                    result.postValue(Reply.parse(action, challenge, received.code(), json,
                            received.header("Retry-After"), System.currentTimeMillis()));
                } catch (IOException error) {
                    onFailure(call, error);
                }
            }
        });
    }

    @Override protected void onCleared() {
        if (pending != null) pending.cancel();
    }
}
