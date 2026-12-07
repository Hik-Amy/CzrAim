package com.czr.aim;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * VPN 抓包 + 改包服务。
 *
 * 逻辑：
 *   1. 建立 TUN，只接管游戏包名
 *   2. 读到上行 UDP：解析命令号
 *      - 0353（开火）：改写飞行方向后发出
 *      - 其他：原样转发
 *      同时把下行包喂给 World 更新玩家坐标
 *   3. 下行包是游戏自己 socket 收的，这里只能看到上行
 */
public class CaptureService extends VpnService implements Runnable {

    private static final String TAG = "CzrAim";
    public static final String ACTION_START = "com.czr.aim.START";
    public static final String ACTION_STOP = "com.czr.aim.STOP";

    private static final String CH = "czraim";
    private static final int NOTI = 0x1001;

    private static final String TUN_ADDR = "10.222.0.2";
    private static final String TUN_ROUTE = "10.222.0.0";
    private static final int TUN_PREFIX = 24;
    private static final int MTU = 1500;

    static volatile boolean RUNNING;
    static volatile long PACKETS;
    static volatile long REWRITTEN;

    private ParcelFileDescriptor tun;
    private volatile boolean running;
    private Thread reader;
    private final Map<String, DatagramSocket> sockets = new ConcurrentHashMap<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        startForeground(NOTI, notification());
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        start();
        return START_STICKY;
    }

    private void start() {
        if (running) return;
        Builder b = new Builder();
        b.setSession("CzrAim")
                .addAddress(TUN_ADDR, TUN_PREFIX)
                .addRoute(TUN_ROUTE, TUN_PREFIX)
                .setMtu(MTU);
        String pkg = Prefs.targetPackage(this);
        try {
            if (pkg != null && !pkg.isEmpty()) {
                b.addAllowedApplication(pkg);
            }
            tun = b.establish();
        } catch (Exception e) {
            Log.e(TAG, "establish failed", e);
            stopSelf();
            return;
        }
        if (tun == null) {
            stopSelf();
            return;
        }
        World.reset();
        running = true;
        RUNNING = true;
        PACKETS = 0;
        REWRITTEN = 0;
        reader = new Thread(this, "tun-reader");
        reader.start();
    }

    @Override
    public void run() {
        try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
            byte[] buf = new byte[MTU + 64];
            while (running) {
                int n = in.read(buf);
                if (n <= 0) continue;
                if (((buf[0] & 0xFF) >> 4) != 4) continue;
                handle(buf, n);
            }
        } catch (Exception e) {
            Log.e(TAG, "read loop end", e);
        }
    }

    private void handle(byte[] p, int len) {
        int ihl = (p[0] & 0x0F) * 4;
        if ((p[9] & 0xFF) != 17) return;
        if (len <= ihl + 8) return;

        int dstIp = readInt(p, 16);
        int dstPort = ((p[ihl + 2] & 0xFF) << 8) | (p[ihl + 3] & 0xFF);
        int payOff = ihl + 8;
        int payLen = len - payOff;
        if (payLen <= 0) return;

        byte[] payload = new byte[payLen];
        System.arraycopy(p, payOff, payload, 0, payLen);

        PACKETS++;

        int cmd = Protocol.cmd(payload);
        if (cmd == Protocol.CMD_SCENE) {
            try {
                World.onScene(payload);
            } catch (Throwable t) {
                Log.w(TAG, "scene parse fail", t);
            }
        } else if (cmd == Protocol.CMD_FIRE && World.aimEnabled) {
            byte[] rewritten = rewriteFire(payload);
            if (rewritten != null) payload = rewritten;
        }

        forward(dstIp, dstPort, payload);
    }

    /** 改开火包的方向 */
    private byte[] rewriteFire(byte[] payload) {
        float[] dir = World.dirTo(World.nearestEnemy());
        if (dir == null) return null;
        int[] range = Protocol.findDirField(payload);
        if (range == null) return null;
        int s = range[0], e = range[1];
        byte[] enc = Protocol.encodeVec(dir[0], dir[1], dir[2]);
        if (enc.length != e - s) return null;   // 长度不一致就不改
        byte[] out = payload.clone();
        System.arraycopy(enc, 0, out, s, enc.length);
        REWRITTEN++;
        return out;
    }

    private void forward(int dstIp, int dstPort, byte[] payload) {
        String key = ip(dstIp) + ":" + dstPort;
        try {
            DatagramSocket s = sockets.get(key);
            if (s == null) {
                s = new DatagramSocket();
                protect(s);
                sockets.put(key, s);
            }
            s.send(new DatagramPacket(payload, payload.length,
                    InetAddress.getByAddress(intToBytes(dstIp)), dstPort));
        } catch (Exception e) {
            Log.w(TAG, "forward fail", e);
        }
    }

    // ---------- 通知 ----------
    private Notification notification() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        return b.setContentTitle("CzrAim 运行中")
                .setContentText("抓包与透视已启用")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CH, "CzrAim", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        RUNNING = false;
        try { if (tun != null) tun.close(); } catch (Exception ignored) { }
        for (DatagramSocket s : sockets.values()) {
            try { s.close(); } catch (Exception ignored) { }
        }
        sockets.clear();
        super.onDestroy();
    }

    private static int readInt(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static byte[] intToBytes(int v) {
        return ByteBuffer.allocate(4).putInt(v).array();
    }

    static String ip(int v) {
        return ((v >> 24) & 0xFF) + "." + ((v >> 16) & 0xFF) + "."
                + ((v >> 8) & 0xFF) + "." + (v & 0xFF);
    }
}
