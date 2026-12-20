package com.example.chatapp.chat;

import android.graphics.Color;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.TextView;
import com.example.chatapp.R;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoTrack;

/** A renderer belongs to a window. Detach sinks before releasing peers or rotating. */
final class RoomTiles {
    private final List<Runnable> detach = new ArrayList<>();
    private GridLayout grid;

    void clear() {
        for (Runnable release : detach) release.run();
        detach.clear();
        if (grid != null) grid.removeAllViews();
        grid = null;
    }

    void show(ChatActivity host, CallSheet sheet, JSONArray participants,
              RoomMedia media, Map<Long,VideoTrack> remote) {
        clear();
        if (participants == null || media == null) return;
        int count = participants.length();
        boolean video = media.video != null;
        boolean tiled = video || count > 1;
        sheet.visible(R.id.rtcHalo,!tiled);
        if (!tiled) return;
        grid = sheet.findViewById(R.id.rtcTiles);
        int columns = count <= 2 && host.getResources().getDisplayMetrics().widthPixels
                < host.getResources().getDisplayMetrics().heightPixels ? 1 : 2;
        if (count == 1) columns = 1;
        grid.setColumnCount(columns);
        grid.setRowCount((count+columns-1)/columns);
        int unit = Math.max(1,Math.round(host.getResources().getDisplayMetrics().density));
        for (int index = 0; index < count; index++) {
            JSONObject person = participants.optJSONObject(index);
            if (person == null) continue;
            long id = person.optLong("userId");
            String name = person.optString("displayName");
            boolean self = host.accountId() == id;
            VideoTrack track = self ? media.video : remote.get(id);
            FrameLayout tile = new FrameLayout(host);
            tile.setBackgroundColor(Color.rgb(36,57,51));
            GridLayout.LayoutParams cell = new GridLayout.LayoutParams(
                    GridLayout.spec(index/columns,1f), GridLayout.spec(index%columns,1f));
            cell.width = cell.height = 0;
            cell.setMargins(unit,unit,unit,unit);
            grid.addView(tile,cell);
            if (track != null && track.enabled()) {
                SurfaceViewRenderer surface = new SurfaceViewRenderer(host);
                surface.init(media.egl.getEglBaseContext(),null);
                surface.setMirror(self && media.front);
                surface.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
                tile.addView(surface,new FrameLayout.LayoutParams(-1,-1));
                track.addSink(surface);
                detach.add(() -> {
                    track.removeSink(surface);
                    surface.release();
                });
            } else {
                ImageView avatar = new ImageView(host);
                tile.addView(avatar,new FrameLayout.LayoutParams(66*unit,66*unit,Gravity.CENTER));
                host.bindAvatar(avatar,name,person.optLong("avatarFileId"));
            }
            TextView label = new TextView(host);
            label.setText(name);
            label.setTextColor(Color.WHITE);
            label.setSingleLine();
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setPadding(10*unit,4*unit,10*unit,4*unit);
            label.setBackgroundColor(0x79000000);
            tile.addView(label,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,Gravity.BOTTOM));
        }
    }
}
