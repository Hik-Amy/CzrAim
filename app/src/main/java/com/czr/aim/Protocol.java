package com.czr.aim;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 游戏 UDP 协议解析。
 *
 * 抓包实证（2026-12，v1.33.30.001）：
 *
 *   UDP 载荷
 *     [0:2]   总长   = 实际长度 + 0x0100  （大端）
 *     [2:4]   固定 0x0607
 *     [4:6]   固定 0x0009
 *     [6:8]   序号
 *     [8:12]  会话标识
 *     [12:14] 命令号
 *         0354 = 场景同步（实体/坐标/动作）
 *         0353 = 开火包（枪口+方向）
 *   protobuf 体从 [14] 开始
 *
 * 场景同步 0354:
 *   field 6 (repeated) = 实体
 *     f1 = 实体 id     f2 = 实例 id     f3 = 类别(4=玩家)
 *     f4 (repeated) = 动作
 *        f1 = kind   (1=位置 2=旋转 31=血量)
 *        f2 = scale  (1000 或 100)
 *        f3 = packed int64 数组
 *
 * 开火包 0353:
 *   0a <len> [f1]   枪口/朝向向量
 *   1a?? 实际是 field3
 *   22 <len> [f4]   飞行方向向量
 *   向量编码：key(0D/15/1D) + varint(zigzag32(round(v*100)))
 */
final class Protocol {

    static final int CMD_SCENE = 0x0354;
    static final int CMD_FIRE = 0x0353;
    static final int HEADER_LEN = 12;

    static final int CAT_PLAYER = 4;

    static final int KIND_POSITION = 1;
    static final int KIND_ROTATION = 2;
    static final int KIND_HP = 31;

    private Protocol() {}

    // ---------- 基础 ----------
    static int cmd(byte[] p) {
        if (p.length < 14) return -1;
        return ((p[12] & 0xFF) << 8) | (p[13] & 0xFF);
    }

    static int seq(byte[] p) {
        if (p.length < 8) return 0;
        return ((p[6] & 0xFF) << 8) | (p[7] & 0xFF);
    }

    // ---------- varint ----------
    static long readVarint(byte[] b, int[] pos) {
        long v = 0;
        int shift = 0;
        int i = pos[0];
        while (i < b.length) {
            int c = b[i++] & 0xFF;
            v |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) {
                pos[0] = i;
                return v;
            }
            shift += 7;
            if (shift > 70) break;
        }
        pos[0] = i;
        return -1;
    }

    static long zigzag(long v) {
        return (v >>> 1) ^ -(v & 1);
    }

    // ---------- protobuf 字段 ----------
    static final class Field {
        int number;
        int wire;
        long varint;
        byte[] bytes;
        double f64;
        float f32;
    }

    static List<Field> fields(byte[] b, int off) {
        List<Field> out = new ArrayList<>();
        int[] pos = {off};
        while (pos[0] < b.length) {
            long tag = readVarint(b, pos);
            if (tag <= 0) break;
            int fn = (int) (tag >>> 3);
            int wt = (int) (tag & 7);
            if (fn == 0) break;
            Field f = new Field();
            f.number = fn;
            f.wire = wt;
            try {
                switch (wt) {
                    case 0:
                        f.varint = readVarint(b, pos);
                        if (f.varint < 0) return out;
                        break;
                    case 2: {
                        long len = readVarint(b, pos);
                        if (len < 0 || pos[0] + len > b.length) return out;
                        f.bytes = new byte[(int) len];
                        System.arraycopy(b, pos[0], f.bytes, 0, (int) len);
                        pos[0] += (int) len;
                        break;
                    }
                    case 5:
                        if (pos[0] + 4 > b.length) return out;
                        f.f32 = ByteBuffer.wrap(b, pos[0], 4)
                                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat();
                        pos[0] += 4;
                        break;
                    case 1:
                        if (pos[0] + 8 > b.length) return out;
                        f.f64 = ByteBuffer.wrap(b, pos[0], 8)
                                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getDouble();
                        pos[0] += 8;
                        break;
                    default:
                        return out;
                }
            } catch (Exception e) {
                return out;
            }
            out.add(f);
        }
        return out;
    }

    // ---------- packed int64 ----------
    static long[] packedVarints(byte[] b) {
        List<Long> out = new ArrayList<>();
        int[] pos = {0};
        while (pos[0] < b.length) {
            long v = readVarint(b, pos);
            if (v < 0) break;
            out.add(v);
        }
        long[] r = new long[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    // ---------- 实体 ----------
    static final class Entity {
        int id;
        int iid;
        int cat;
        float x = Float.NaN, y = Float.NaN, z = Float.NaN;
        float hp = -1;
        boolean hasPos;

        boolean isPlayer() {
            return cat == CAT_PLAYER;
        }
    }

    static List<Entity> parseScene(byte[] payload) {
        List<Entity> out = new ArrayList<>();
        int off = HEADER_LEN + 2;
        if (off >= payload.length) return out;
        for (Field f : fields(payload, off)) {
            if (f.number != 6 || f.bytes == null) continue;
            Entity e = parseEntity(f.bytes);
            if (e != null) out.add(e);
        }
        return out;
    }

    private static Entity parseEntity(byte[] b) {
        Entity e = new Entity();
        boolean hasId = false;
        for (Field f : fields(b, 0)) {
            if (f.number == 1 && f.wire == 0) {
                e.id = (int) f.varint;
                hasId = true;
            } else if (f.number == 2 && f.wire == 0) {
                e.iid = (int) f.varint;
            } else if (f.number == 3 && f.wire == 0) {
                e.cat = (int) f.varint;
            } else if (f.number == 4 && f.bytes != null) {
                applyAction(e, f.bytes);
            }
        }
        return hasId ? e : null;
    }

    private static void applyAction(Entity e, byte[] actionBlob) {
        int kind = -1;
        long scale = 0;
        long[] vals = null;
        for (Field f : fields(actionBlob, 0)) {
            if (f.number == 1 && f.wire == 0) kind = (int) f.varint;
            else if (f.number == 2 && f.wire == 0) scale = f.varint;
            else if (f.number == 3) {
                if (f.bytes != null) vals = packedVarints(f.bytes);
                else if (f.wire == 0) vals = new long[]{f.varint};
            }
        }
        if (vals == null) return;
        if (kind == KIND_POSITION && scale > 0 && vals.length >= 3) {
            e.x = (float) (zigzag(vals[0]) / (double) scale);
            e.y = (float) (zigzag(vals[1]) / (double) scale);
            e.z = (float) (zigzag(vals[2]) / (double) scale);
            e.hasPos = true;
        } else if (kind == KIND_HP && vals.length >= 1) {
            e.hp = vals[0];
        }
    }

    // ---------- 开火包 ----------
    /**
     * 开火包布局（实测 35~45 字节）：
     *   [0:12]  传输头
     *   [12:14] 0353
     *   [14]    0a
     *   [15]    len1
     *   [16..]  vec1（朝向）
     *   ...     1a/22 等字段
     * 返回方向向量所在的 [start,end)，失败返回 null。
     */
    static int[] findDirField(byte[] payload) {
        int i = HEADER_LEN + 2;
        int n = payload.length;
        // 遍历顶层字段，找最后一个 wire=2 且内容是 0D/15/1D 开头向量的字段
        int[] best = null;
        int[] pos = {i};
        while (pos[0] < n) {
            long tag = readVarint(payload, pos);
            if (tag <= 0) break;
            int fn = (int) (tag >>> 3);
            int wt = (int) (tag & 7);
            if (wt == 0) {
                readVarint(payload, pos);
                continue;
            }
            if (wt != 2) break;
            long len = readVarint(payload, pos);
            if (len <= 0 || pos[0] + len > n) break;
            int start = pos[0];
            int end = start + (int) len;
            if (end - start >= 5 && isVec(payload, start, end)) {
                best = new int[]{start, end};
            }
            pos[0] = end;
        }
        return best;
    }

    private static boolean isVec(byte[] b, int s, int e) {
        return s < e && (b[s] == 0x0D || b[s] == 0x15 || b[s] == 0x1D);
    }

    /** 解码向量（长度 3，不存在的轴为 0） */
    static float[] decodeVec(byte[] b, int s, int e) {
        float[] v = new float[3];
        int i = s;
        while (i < e) {
            int key = b[i++] & 0xFF;
            int axis = key == 0x0D ? 0 : key == 0x15 ? 1 : key == 0x1D ? 2 : -1;
            if (axis < 0) break;
            int[] pos = {i};
            long raw = readVarint(b, pos);
            if (raw < 0) break;
            i = pos[0];
            long z = zigzag(raw & 0xFFFFFFFFL);
            v[axis] = (float) (z / 100.0);
        }
        return v;
    }

    /** 编码向量，固定返回 7 字节（每轴 2 字节 varint） */
    static byte[] encodeVec(float x, float y, float z) {
        byte[] out = new byte[7];
        int n = 0;
        n = putAxis(out, n, 0x0D, x);
        n = putAxis(out, n, 0x15, y);
        n = putAxis(out, n, 0x1D, z);
        return out;
    }

    private static int putAxis(byte[] out, int n, int key, float v) {
        long scaled = Math.round(v * 100.0);
        if (scaled > Integer.MAX_VALUE) scaled = Integer.MAX_VALUE;
        if (scaled < Integer.MIN_VALUE) scaled = Integer.MIN_VALUE;
        int s = (int) scaled;
        long zz = ((long) (s << 1) ^ (s >> 31)) & 0xFFFFFFFFL;
        // 固定 2 字节 varint
        out[n++] = (byte) key;
        out[n++] = (byte) ((zz & 0x7F) | 0x80);
        out[n++] = (byte) ((zz >>> 7) & 0x7F);
        return n;
    }
}
