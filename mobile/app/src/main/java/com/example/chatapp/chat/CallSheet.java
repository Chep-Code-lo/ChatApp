package com.example.chatapp.chat;

import android.app.Dialog;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.Chronometer;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.chatapp.R;

/** The same controls and accessible labels for direct calls and rooms. */
final class CallSheet extends Dialog {
    private final ChatActivity host;
    private final Chronometer timer;

    CallSheet(ChatActivity activity) {
        super(activity, android.R.style.Theme_Material_NoActionBar);
        host = activity;
        setCancelable(false);
        setContentView(R.layout.rtc_screen);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        timer = findViewById(R.id.rtcDuration);
    }

    void identity(String name, long avatar) {
        this.<TextView>findViewById(R.id.rtcName).setText(name);
        host.bindAvatar(findViewById(R.id.rtcAvatar),name,avatar);
    }

    void state(boolean video, boolean incoming, boolean controls, int status, long since,
               Runnable accept, Runnable end) {
        this.<TextView>findViewById(R.id.rtcMode).setText(video ? R.string.media_video_call : R.string.media_voice_call);
        TextView state = findViewById(R.id.rtcState);
        state.setVisibility(status == 0 ? View.GONE : View.VISIBLE);
        if (status != 0) state.setText(status);
        visible(R.id.rtcAcceptBlock,incoming);
        visible(R.id.mediaCallMicBlock,controls);
        visible(R.id.mediaCallSpeakerBlock,controls);
        visible(R.id.rtcCameraBlock,controls && video);
        visible(R.id.rtcFlipBlock,controls && video);
        label(R.id.rtcEndButton,R.id.rtcEndLabel,incoming ? R.string.chat_call_reject : R.string.chat_call_end,false);
        findViewById(R.id.rtcAcceptButton).setOnClickListener(v -> accept.run());
        findViewById(R.id.rtcEndButton).setOnClickListener(v -> end.run());
        if (since > 0) {
            timer.setBase(Math.min(since,SystemClock.elapsedRealtime()));
            timer.setVisibility(View.VISIBLE);
            timer.start();
        }
        if (!isShowing()) show();
    }

    void label(int button, int label, int text, boolean selected) {
        View control = findViewById(button);
        control.setSelected(selected);
        control.setContentDescription(host.getString(text));
        this.<TextView>findViewById(label).setText(text);
    }

    void visible(int id, boolean show) {
        findViewById(id).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Override public void dismiss() {
        timer.stop();
        super.dismiss();
    }
}
