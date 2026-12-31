package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.core.RadarConsole;
import com.myhd2.hd2objectives.core.RadarConsole.Stage;

/** The glass, seen from the operator's side. Coordinates increase right and down. */
final class RadarDisplay {
    static final int WIDTH = 252, HEIGHT = 98;
    private static final int BLACK = 0xff070c0f, TRACK = 0xff24343c, DIM = 0xff829ca6;
    private static final int WHITE = 0xffedf6f6, YELLOW = 0xffffd447, GREEN = 0xff59f894, RED = 0xffff5353;

    private RadarDisplay() {}

    /** Separate depth layers keep the face legible when the shared renderer sorts quads. */
    interface Pen {
        void quad(int layer, int color, float x0, float y0, float x1, float y1,
                  float x2, float y2, float x3, float y3);

        void text(String value, float cx, float cy, float height, float maxWidth, int color);

        default void box(int layer, int color, float x, float y, float w, float h) {
            quad(layer, color, x, y, x + w, y, x + w, y + h, x, y + h);
        }
    }

    static void standby(Pen p, boolean done, boolean failed) {
        p.box(0, BLACK, 0, 0, WIDTH, HEIGHT);
        if (failed) {
            p.text("终端离线", 126, 49, 18, 180, RED);
        } else if (done) {
            p.quad(1, GREEN, 35, 49, 41, 43, 54, 56, 48, 62);
            p.quad(1, GREEN, 48, 62, 76, 34, 82, 40, 54, 68);
            p.text("上传完成", 161, 49, 22, 140, GREEN);
        }
    }

    static void draw(Pen p, Stage stage, int sequence, int entered, int errorTicks,
                     int elapsed, int duration, float azimuth, float target, float tolerance,
                     boolean occupied, boolean aligned, boolean running) {
        standby(p, stage == Stage.DONE, false);
        switch (stage) {
            case OFF -> {
                p.box(1, WHITE, 66, 36, 26, 26);
                p.text("E", 79, 49, 18, 21, BLACK);
                p.text("启动终端", 152, 49, 17, 99, WHITE);
            }
            case CODE -> code(p, sequence, entered, errorTicks, occupied);
            case LOADING, UPLOADING -> progress(p, stage, elapsed, duration, running);
            case SWITCH -> liftSwitch(p, 0, occupied);
            case LIFTING -> {
                if (elapsed < RadarConsole.GESTURE_TICKS) {
                    liftSwitch(p, (elapsed + 1F) / RadarConsole.GESTURE_TICKS, true);
                } else progress(p, stage, elapsed, duration, running);
            }
            case ALIGN, READY -> dial(p, azimuth, target, tolerance, aligned || stage == Stage.READY,
                    stage == Stage.READY);
            case DONE -> { /* The completion light also works outside packet range. */ }
        }
    }

    private static void steps(Pen p, int step, int color) {
        for (int i = 0; i < 4; i++) {
            p.box(1, i < step ? color : TRACK, 170 + i * 18, 15, 14, 4);
        }
    }

    private static void code(Pen p, int sequence, int entered, int errorTicks, boolean occupied) {
        boolean error = errorTicks > 0;
        float shake = error ? (float) Math.sin((12 - errorTicks) * 2.4) * errorTicks / 4F : 0;
        steps(p, 1, error ? RED : YELLOW);
        for (int i = 0; i < RadarConsole.CODE_LENGTH; i++) {
            float x = 40 + i * 43 + shake;
            int color = error ? RED : i < entered ? YELLOW : WHITE;
            arrow(p, x, 54, (sequence >>> (2 * i)) & 3, color);
            p.box(1, error || i < entered ? color : TRACK, x - 14, 78, 28, 3);
        }
        p.text(occupied ? "WASD  输入方向码" : "按 E 继续输入", occupied ? 68 : 50, 17, 12, 110,
                error ? RED : WHITE);
    }

    // Explicit vector strokes avoid narrow, missing or inconsistent arrow glyphs in resource packs.
    private static void arrow(Pen p, float x, float y, int dir, int color) {
        int dx = dir == 1 ? -1 : dir == 3 ? 1 : 0;
        int dy = dir == 0 ? -1 : dir == 2 ? 1 : 0;
        p.quad(2, color, x - dx * 13 - dy * 3, y - dy * 13 + dx * 3,
                x + dx * 8 - dy * 3, y + dy * 8 + dx * 3,
                x + dx * 8 + dy * 3, y + dy * 8 - dx * 3,
                x - dx * 13 + dy * 3, y - dy * 13 - dx * 3);
        for (int side = -1; side <= 1; side += 2) {
            p.quad(2, color, x + dx * 15, y + dy * 15,
                    x + dx * 2 + side * dy * 13, y + dy * 2 - side * dx * 13,
                    x - dx * 2 + side * dy * 9, y - dy * 2 - side * dx * 9,
                    x + dx * 7, y + dy * 7);
        }
    }

    private static void progress(Pen p, Stage stage, int elapsed, int duration, boolean running) {
        boolean lifting = stage == Stage.LIFTING;
        boolean upload = stage == Stage.UPLOADING;
        int total = Math.max(1, duration);
        float fraction = Math.clamp(elapsed, 0, total) / (float) total;
        steps(p, lifting ? 2 : upload ? 4 : 1, YELLOW);
        p.box(1, TRACK, 15, 63, 222, 14);
        if (fraction > 0) p.box(2, YELLOW, 15, 63, 222 * fraction, 14);
        int seconds = Math.max(0, (total - elapsed + 19) / 20);
        String value = lifting ? (seconds < 10 ? "00:0" : "00:") + seconds : (int) (fraction * 100) + "%";
        p.text("雷达站", 32, 17, 10, 38, DIM);
        String title = upload ? (running ? "正在上传" : "上传暂停") : "正在加载";
        p.text(lifting ? "雷达升起中" : title,
                lifting ? 60 : 51, 42, 17, 115, WHITE);
        p.text(value, 199, 41, 21, 78, YELLOW);
    }

    private static void liftSwitch(Pen p, float travel, boolean occupied) {
        float knob = 58 - 40 * travel;
        p.box(1, TRACK, 30, 13, 42, 3);
        p.box(1, TRACK, 30, 82, 42, 3);
        p.box(1, TRACK, 30, 16, 3, 66);
        p.box(1, TRACK, 69, 16, 3, 66);
        arrow(p, 51, 37, 0, DIM);
        p.box(3, YELLOW, 35, knob, 32, 22);
        p.box(4, BLACK, 43, knob + 10, 16, 2);
        p.box(1, WHITE, 110, 54, 24, 22);
        steps(p, 2, YELLOW);
        p.text("升起雷达塔？", 162, 36, 17, 140, WHITE);
        p.text(occupied ? "W" : "E", 122, 65, 16, 20, BLACK);
        p.text(occupied ? "向上滑动" : "接管终端", 175, 65, 14, 76, YELLOW);
    }

    private static void dial(Pen p, float azimuth, float target, float tolerance,
                             boolean aligned, boolean ready) {
        int rim = aligned ? GREEN : WHITE;
        arc(p, 1, TRACK, 0, 33, 0, 360, 64);
        arc(p, 2, rim, 33, 35, 0, 360, 64);
        for (int a = 0; a < 360; a += 15) {
            boolean major = a % 90 == 0;
            arc(p, 2, major ? rim : DIM, major ? 26 : 30, 33, a - 1.5F, a + 1.5F, 1);
        }
        arc(p, 3, aligned ? GREEN : YELLOW, 0, 38, target - tolerance, target + tolerance, 5);
        float x = dx(azimuth), y = dy(azimuth);
        int needle = aligned ? BLACK : WHITE;
        p.quad(4, needle, 52 + x * 30, 52 + y * 30,
                52 - y * 4, 52 + x * 4, 52 - x * 5, 52 - y * 5, 52 + y * 4, 52 - x * 4);
        steps(p, ready ? 4 : 3, aligned ? GREEN : YELLOW);
        p.text("N", 52, 8, 9, 15, rim);
        if (ready) {
            p.text("信号锁定", 168, 38, 18, 124, GREEN);
            p.text("使用战备「上传数据」", 168, 69, 12, 144, WHITE);
        } else if (aligned) {
            p.text("已对准", 168, 38, 18, 124, GREEN);
            p.text("正在建立连接", 168, 69, 13, 145, WHITE);
        } else {
            p.text("对准驱逐舰", 168, 38, 17, 130, WHITE);
            p.text("A / D  转动阀门", 168, 69, 13, 145, YELLOW);
        }
    }

    // Minecraft yaw increases clockwise. North (-Z, yaw 180) is at the top of the dial.
    private static float dx(float yaw) { return -(float) Math.sin(Math.toRadians(yaw)); }
    private static float dy(float yaw) { return (float) Math.cos(Math.toRadians(yaw)); }

    private static void arc(Pen p, int layer, int color, float inner, float outer,
                            float start, float end, int segments) {
        float x = dx(start), y = dy(start);
        for (int i = 1; i <= segments; i++) {
            float a = start + (end - start) * i / segments;
            float u = dx(a), v = dy(a);
            p.quad(layer, color, 52 + inner * x, 52 + inner * y, 52 + outer * x, 52 + outer * y,
                    52 + outer * u, 52 + outer * v, 52 + inner * u, 52 + inner * v);
            x = u;
            y = v;
        }
    }
}
