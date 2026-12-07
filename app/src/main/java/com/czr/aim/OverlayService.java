package com.czr.aim;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.List;

/** 悬浮层：画敌我位置（俯视雷达 + 屏幕框），以及一个可拖动的开关按钮。 */
public class OverlayService extends Service {

    public static final String ACTION_SHOW = "com.czr.aim.SHOW";
    public static final String ACTION_HIDE = "com.czr.aim.HIDE";
    public static final String ACTION_TOGGLE = "com.czr.aim.TOGGLE";

    private static final String CH = "czraim-ov";
    private static final int NOTI = 0x1002;

    private WindowManager wm;
    private RadarView radar;
    private TextView btn;
    private WindowManager.LayoutParams radarLp, btnLp;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        createChannel();
        startForeground(NOTI, notification());
        String a = intent == null ? ACTION_SHOW : intent.getAction();
        if (ACTION_HIDE.equals(a)) { detach(); return START_NOT_STICKY; }
        if (ACTION_TOGGLE.equals(a)) {
            if (radar != null) detach(); else attach();
            return START_STICKY;
        }
        attach();
        return START_STICKY;
    }

    private void attach() {
        if (radar != null) return;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        radar = new RadarView(this);
        radarLp = new WindowManager.LayoutParams(
                520, 520,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        radarLp.gravity = Gravity.TOP | Gravity.START;
        radarLp.x = 24;
        radarLp.y = 220;

        btn = new TextView(this);
        btn.setText("ESP");
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(13);
        btn.setPadding(28, 14, 28, 14);
        btn.setBackgroundColor(0xCC1565C0);
        btnLp = new WindowManager.LayoutParams(
                180, WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        btnLp.gravity = Gravity.TOP | Gravity.START;
        btnLp.x = 40;
        btnLp.y = 140;
        btn.setOnTouchListener(new DragToggle());

        try {
            wm.addView(radar, radarLp);
            wm.addView(btn, btnLp);
        } catch (Exception e) {
            radar = null;
            return;
        }
        h.post(tick);
    }

    private void detach() {
        h.removeCallbacks(tick);
        if (wm != null) {
            if (radar != null) { try { wm.removeView(radar); } catch (Exception ignored) { } }
            if (btn != null) { try { wm.removeView(btn); } catch (Exception ignored) { } }
        }
        radar = null;
        btn = null;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (radar == null) return;
            radar.invalidate();
            h.postDelayed(this, 33);
        }
    };

    @Override public void onDestroy() { detach(); super.onDestroy(); }

    private final class DragToggle implements View.OnTouchListener {
        int sx, sy; float dx, dy; boolean moved;
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    sx = btnLp.x; sy = btnLp.y;
                    dx = e.getRawX(); dy = e.getRawY();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - dx) > 8 || Math.abs(e.getRawY() - dy) > 8) moved = true;
                    if (moved) {
                        btnLp.x = sx + (int) (e.getRawX() - dx);
                        btnLp.y = sy + (int) (e.getRawY() - dy);
                        try { wm.updateViewLayout(btn, btnLp); } catch (Exception ignored) { }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) {
                        boolean on = !Prefs.esp(OverlayService.this);
                        Prefs.setEsp(OverlayService.this, on);
                        World.espEnabled = on;
                        btn.setText(on ? "ESP" : "OFF");
                        btn.setBackgroundColor(on ? 0xCC1565C0 : 0xCC555555);
                    }
                    return true;
            }
            return false;
        }
    }

    /** 俯视雷达：自己居中，敌人按相对位置画点 */
    static final class RadarView extends View {
        private final Paint bg = new Paint();
        private final Paint grid = new Paint();
        private final Paint me = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint enemy = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint link = new Paint();
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final float SCALE = 3.2f;   // 1 米 = 3.2 px

        RadarView(android.content.Context c) {
            super(c);
            bg.setColor(0x99000000);
            grid.setColor(0x33FFFFFF);
            grid.setStrokeWidth(1f);
            me.setColor(0xFF00E676);
            enemy.setColor(0xFFFF3D45);
            link.setColor(0x88FF3D45);
            link.setStrokeWidth(1.5f);
            text.setColor(0xFFFFFFFF);
            text.setTextSize(22f);
        }

        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            int w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;

            bg.setAlpha(0x99);
            cv.drawCircle(cx, cy, Math.min(w, h) / 2f, bg);

            cv.drawLine(cx, 0, cx, h, grid);
            cv.drawLine(0, cy, w, cy, grid);
            for (int r = 50; r < Math.min(w, h) / 2; r += 50) {
                cv.drawCircle(cx, cy, r, grid);
            }

            World.Player self = World.self();
            if (self == null) {
                text.setColor(0xFFFFD54F);
                cv.drawText("等待数据…", cx - 60, cy, text);
                return;
            }

            List<World.Player> es = World.enemies();
            float maxR = Math.min(w, h) / 2f;
            for (World.Player p : es) {
                float dx = (p.x - self.x) * SCALE;
                float dz = (p.z - self.z) * SCALE;
                float r = (float) Math.sqrt(dx * dx + dz * dz);
                if (r > maxR) {
                    // 超出雷达范围，压在边缘
                    float k = maxR / r;
                    dx *= k; dz *= k;
                }
                float px = cx + dx, py = cy + dz;
                cv.drawLine(cx, cy, px, py, link);
                cv.drawCircle(px, py, 7f, enemy);

                float dist = (float) Math.sqrt(
                        (p.x - self.x) * (p.x - self.x) + (p.z - self.z) * (p.z - self.z));
                text.setColor(0xFFFFCDD2);
                text.setTextSize(18f);
                cv.drawText(String.format("%.0fm", dist), px + 10, py + 6, text);
            }

            cv.drawCircle(cx, cy, 9f, me);
            text.setColor(0xFFFFFFFF);
            text.setTextSize(20f);
            cv.drawText(String.format("我 %.0f,%.0f  敌 %d", self.x, self.z, es.size()),
                    cx + 14, cy - 12, text);
        }
    }

    private Notification notification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        return b.setContentTitle("CzrAim 悬浮层")
                .setContentText("雷达运行中")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CH, "CzrAim 悬浮层", NotificationManager.IMPORTANCE_MIN));
            }
        }
    }
}
