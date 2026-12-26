package com.soundcutter;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends Activity {
    private static final int CAPTURE = 1;
    private Button toggle;
    private ArrayAdapter<String> adapter;
    private final List<File> files = new ArrayList<>();
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refresh(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = Ui.page(this);

        toggle = Ui.button(this, "", v -> toggle());
        toggle.setTextSize(20);
        root.addView(toggle);
        TextView help = new TextView(this);
        help.setText("녹음 시작 → 화면 캡처 동의('전체 화면') → 소리를 낼 앱 재생 → 돌아와서 정지\n"
                + "통화 소리, 녹음을 차단한 앱(일부 음원·OTT)은 무음으로 녹음됩니다.");
        root.addView(help);

        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, position, id) -> {
            if (RecordService.recording && position == 0) return;
            startActivity(new Intent(this, EditorActivity.class).putExtra("path", files.get(position).getPath()));
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    // 33 미만에는 내보내기 플래그가 없다. 브로드캐스트는 setPackage로 이 앱에만 보낸다.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(RecordService.CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, filter);
        refresh();
    }

    @Override protected void onPause() {
        unregisterReceiver(receiver);
        super.onPause();
    }

    private void refresh() {
        toggle.setText(RecordService.recording ? "■ 녹음 정지" : "● 녹음 시작");
        File[] found = RecordService.folder(this).listFiles((d, n) -> n.endsWith(".wav"));
        files.clear();
        adapter.clear();
        if (found == null) return;
        Arrays.sort(found, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : found) {
            files.add(f);
            adapter.add(f.getName() + "\n" + Wav.time(Wav.durationMs(f)) + " · " + (f.length() / 1024 / 1024) + "MB");
        }
    }

    private void toggle() {
        if (RecordService.recording) {
            startService(new Intent(this, RecordService.class).setAction(RecordService.STOP));
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            String[] wanted = Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO};
            requestPermissions(wanted, 0);
            return;
        }
        startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), CAPTURE);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggle();
        else Toast.makeText(this, "설정에서 마이크 권한을 허용해 주세요 (내부 녹음에도 필요)", Toast.LENGTH_LONG).show();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code != CAPTURE || result != RESULT_OK || data == null) return;
        startForegroundService(new Intent(this, RecordService.class).putExtra("data", data));
    }
}
