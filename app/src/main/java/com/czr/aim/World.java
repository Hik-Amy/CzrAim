package com.czr.aim;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 全局世界状态：玩家表、自己、相机。线程安全。 */
final class World {

    static final class Player {
        int id;
        float x, y, z;
        float hp = 100;
        boolean hasPos;
        long updatedAt;
        float lastX, lastZ;
        long lastAt;
        float vx, vz;      // 速度 m/s，用于预判

        void update(Protocol.Entity e) {
            long now = System.currentTimeMillis();
            if (hasPos && lastAt > 0) {
                float dt = (now - lastAt) / 1000f;
                if (dt > 0.01f && dt < 1f) {
                    vx = (e.x - x) / dt;
                    vz = (e.z - z) / dt;
                }
            }
            lastX = x;
            lastZ = z;
            lastAt = now;
            x = e.x;
            y = e.y;
            z = e.z;
            hasPos = true;
            if (e.hp >= 0) hp = e.hp;
            updatedAt = now;
        }
    }

    private static final CopyOnWriteArrayList<Player> PLAYERS = new CopyOnWriteArrayList<>();
    private static volatile Player SELF;
    private static volatile long SELF_AT;

    static volatile boolean aimEnabled = false;
    static volatile float maxDistance = 200f;
    static volatile boolean espEnabled = true;

    private World() {}

    static void reset() {
        PLAYERS.clear();
        SELF = null;
    }

    /** 处理一个场景同步包 */
    static void onScene(byte[] payload) {
        List<Protocol.Entity> ents = Protocol.parseScene(payload);
        if (ents.isEmpty()) return;
        long now = System.currentTimeMillis();

        for (Protocol.Entity e : ents) {
            if (!e.isPlayer() || !e.hasPos) continue;
            Player p = find(e.id);
            if (p == null) {
                p = new Player();
                p.id = e.id;
                PLAYERS.add(p);
            }
            p.update(e);
        }

        // 清理 5 秒没更新的
        for (Player p : PLAYERS) {
            if (now - p.updatedAt > 5000) PLAYERS.remove(p);
        }

        // 识别自己：第一个出现的玩家，且此后持续更新
        if (SELF == null && !PLAYERS.isEmpty()) {
            SELF = PLAYERS.get(0);
            SELF_AT = now;
        }
        if (SELF != null) {
            for (Player p : PLAYERS) {
                if (p.id == SELF.id) { SELF = p; break; }
            }
        }
    }

    private static Player find(int id) {
        for (Player p : PLAYERS) if (p.id == id) return p;
        return null;
    }

    static Player self() {
        return SELF;
    }

    static List<Player> enemies() {
        List<Player> out = new ArrayList<>();
        if (SELF == null) return out;
        for (Player p : PLAYERS) {
            if (p.id == SELF.id) continue;
            if (!p.hasPos || p.hp <= 0) continue;
            out.add(p);
        }
        return out;
    }

    /** 选最近的敌人，返回目标坐标 [x,y,z]，没有返回 null */
    static float[] nearestEnemy() {
        if (SELF == null || !SELF.hasPos) return null;
        Player best = null;
        float bestD = Float.MAX_VALUE;
        for (Player p : enemies()) {
            float dx = p.x - SELF.x;
            float dz = p.z - SELF.z;
            float d = (float) Math.sqrt(dx * dx + dz * dz);
            if (d > maxDistance) continue;
            if (d < bestD) { bestD = d; best = p; }
        }
        if (best == null) return null;
        return new float[]{best.x, best.y + 1.2f, best.z};
    }

    /** 算从自己到目标的单位方向 */
    static float[] dirTo(float[] target) {
        if (SELF == null || target == null) return null;
        float dx = target[0] - SELF.x;
        float dy = target[1] - (SELF.y + 1.2f);
        float dz = target[2] - SELF.z;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.001f) return null;
        return new float[]{dx / len, dy / len, dz / len};
    }
}
