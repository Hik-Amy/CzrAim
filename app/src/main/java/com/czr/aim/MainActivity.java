package com.czr.aim;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {

    private static final int REQ_VPN = 1001;

    private EditText pkg;
    private TextView status;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int n = World.enemies().size();
            World.Player me = World.self();
            String selfStr = me == null ? "-" : String.format("%.1f, %.1f", me.x, me.z);
            status.setText(
                    (CaptureService.RUNNING ? "● 运行中" : "○ 未运行")
                            + "   包 " + CaptureService.PACKETS
                            + "   改包 " + CaptureService.REWRITTEN
                            + "\n敌人 " + n + "   我 " + selfStr);
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("CzrAim");
        title.setTextSize(22);
        root.addView(title);

        pkg = new EditText(this);
        pkg.setHint("游戏包名");
        pkg.setText(Prefs.targetPackage(this));
        pkg.setTextSize(13);
        root.addView(pkg);

        Button start = new Button(this);
        start.setText("启动 VPN");
        start.setOnClickListener(v -> {
            Prefs.setTargetPackage(this, pkg.getText().toString().trim());
            if (!Settings.canDrawOverlays(this)) { askOverlay(); return; }
            Intent prep = VpnService.prepare(this);
            if (prep != null) startActivityForResult(prep, REQ_VPN);
            else launch();
        });
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("停止");
        stop.setOnClickListener(v -> {
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
            startService(new Intent(this, OverlayService.class)
                    .setAction(OverlayService.ACTION_HIDE));
        });
        root.addView(stop);

        Switch espSw = new Switch(this);
        espSw.setText("显示雷达 / 透视");
        espSw.setChecked(Prefs.esp(this));
        World.espEnabled = espSw.isChecked();
        espSw.setOnCheckedChangeListener((v, on) -> {
            Prefs.setEsp(this, on);
            World.espEnabled = on;
            startService(new Intent(this, OverlayService.class)
                    .setAction(on ? OverlayService.ACTION_SHOW : OverlayService.ACTION_HIDE));
        });
        root.addView(espSw);

        Switch aimSw = new Switch(this);
        aimSw.setText("自动瞄准（改开火方向）");
        aimSw.setChecked(Prefs.aim(this));
        World.aimEnabled = aimSw.isChecked();
        aimSw.setOnCheckedChangeListener((v, on) -> {
            Prefs.setAim(this, on);
            World.aimEnabled = on;
        });
        root.addView(aimSw);

        TextView distLabel = new TextView(this);
        distLabel.setText("最大距离 " + (int) Prefs.maxDist(this) + " m");
        distLabel.setTextSize(13);
        root.addView(distLabel);

        SeekBar dist = new SeekBar(this);
        dist.setMax(400);
        dist.setProgress((int) Prefs.maxDist(this));
        World.maxDistance = Prefs.maxDist(this);
        dist.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                if (p < 5) p = 5;
                distLabel.setText("最大距离 " + p + " m");
                Prefs.setMaxDist(MainActivity.this, p);
                World.maxDistance = p;
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(dist);

        Button overlay = new Button(this);
        overlay.setText("授予悬浮窗权限");
        overlay.setOnClickListener(v -> askOverlay());
        root.addView(overlay);

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, pad, 0, 0);
        root.addView(status);

        ScrollView sc = new ScrollView(this);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        h.post(tick);
    }

    private void launch() {
        startService(new Intent(this, OverlayService.class)
                .setAction(Prefs.esp(this) ? OverlayService.ACTION_SHOW
                        : OverlayService.ACTION_HIDE));
        Intent i = new Intent(this, CaptureService.class)
                .setAction(CaptureService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    @Override
    protected void onActivityResult(int rq, int rs, Intent d) {
        super.onActivityResult(rq, rs, d);
        if (rq == REQ_VPN && rs == RESULT_OK) launch();
    }

    private void askOverlay() {
        if (Build.VERSION.SDK_INT >= 23) {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
