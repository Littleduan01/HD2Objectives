package com.myhd2.hd2objectives.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;

/**
 * Coloured line geometry for the objective structures.
 *
 * <p>Section 12 asks for a playable Minecraft-style blockout and says in the same breath not to
 * spend the task's budget on modelling. So the structures are built from axis-aligned edges emitted
 * directly into a line-render buffer: no geometry files, no texture atlas, no model loader, and
 * nothing to regenerate when the blockout changes.
 *
 * <p><b>Why not a {@code BlockModel}.</b> A JSON model would need a texture per state, and every
 * state this task has to show — the dish's rotation, the terminal's light, the node's damage — is a
 * value the server pushes at runtime. Emitting edges with the value already applied is less code
 * than authoring models for each combination and then selecting among them.
 *
 * <p><b>Edges only, deliberately.</b> One render type ({@link RenderType#lines()}) for everything
 * keeps the whole blockout in a single buffer with a single vertex format. A filled panel would need
 * a quad render type, a different vertex format and a second pass, and section 48's "simple screen /
 * light state" is legible as a dense grid of edges in a bright colour. Fewer moving parts for the
 * same read-out.
 */
final class ObjectiveBoxes {

    /** One emissive colour family so the three structures read as a set. */
    static final int HD2_YELLOW = 0xFFD24A;
    static final int HD2_STEEL = 0x9AA3AD;
    static final int HD2_DARK = 0x3B4048;
    static final int HD2_GREEN = 0x54E06A;
    static final int HD2_RED = 0xE0524A;
    static final int HD2_CARAPACE = 0x7A4FA8;

    private ObjectiveBoxes() {
    }

    /** Emits a wireframe box in block-local coordinates. */
    static void wireBox(PoseStack pose, VertexConsumer buffer, float x1, float y1, float z1,
                        float x2, float y2, float z2, int colour) {
        Matrix4f matrix = pose.last().pose();
        float r = red(colour);
        float g = green(colour);
        float b = blue(colour);
        float a = alpha(colour);

        edge(buffer, matrix, x1, y1, z1, x2, y1, z1, r, g, b, a);
        edge(buffer, matrix, x2, y1, z1, x2, y1, z2, r, g, b, a);
        edge(buffer, matrix, x2, y1, z2, x1, y1, z2, r, g, b, a);
        edge(buffer, matrix, x1, y1, z2, x1, y1, z1, r, g, b, a);

        edge(buffer, matrix, x1, y2, z1, x2, y2, z1, r, g, b, a);
        edge(buffer, matrix, x2, y2, z1, x2, y2, z2, r, g, b, a);
        edge(buffer, matrix, x2, y2, z2, x1, y2, z2, r, g, b, a);
        edge(buffer, matrix, x1, y2, z2, x1, y2, z1, r, g, b, a);

        edge(buffer, matrix, x1, y1, z1, x1, y2, z1, r, g, b, a);
        edge(buffer, matrix, x2, y1, z1, x2, y2, z1, r, g, b, a);
        edge(buffer, matrix, x2, y1, z2, x2, y2, z2, r, g, b, a);
        edge(buffer, matrix, x1, y1, z2, x1, y2, z2, r, g, b, a);
    }

    /** A single line, for the dish's radial spokes and the terminal's antenna. */
    static void line(PoseStack pose, VertexConsumer buffer, float[] from, float[] to, int colour) {
        edge(buffer, pose.last().pose(), from[0], from[1], from[2], to[0], to[1], to[2], red(colour),
                green(colour), blue(colour), alpha(colour));
    }

    /**
     * A filled-looking panel built from parallel edges.
     *
     * <p>The terminal screen and the dish face are the two places a wireframe would not read as
     * "this is the interactive part", so they are drawn as a tight grid instead. Twenty lines is
     * indistinguishable from a fill at any distance a player will look from, and it stays inside the
     * single line render type.
     *
     * @param horizontal true to run the grid lines along X, false to run them along Y
     */
    static void panel(PoseStack pose, VertexConsumer buffer, float x1, float y1, float z1, float x2,
                      float y2, float z2, int colour, boolean horizontal, int steps) {
        int n = Math.max(2, Math.min(24, steps));
        for (int i = 0; i <= n; i++) {
            float t = i / (float) n;
            if (horizontal) {
                float y = y1 + (y2 - y1) * t;
                edge(buffer, pose.last().pose(), x1, y, z1, x2, y, z2, red(colour), green(colour),
                        blue(colour), alpha(colour));
            } else {
                float x = x1 + (x2 - x1) * t;
                edge(buffer, pose.last().pose(), x, y1, z1, x, y2, z2, red(colour), green(colour),
                        blue(colour), alpha(colour));
            }
        }
    }

    /** A ring of edges, for the dish's rim. */
    static void ring(PoseStack pose, VertexConsumer buffer, float cx, float cy, float cz,
                     float radius, int segments, int colour, boolean horizontal) {
        int n = Math.max(6, Math.min(64, segments));
        for (int i = 0; i < n; i++) {
            double a0 = (Math.PI * 2.0 * i) / n;
            double a1 = (Math.PI * 2.0 * (i + 1)) / n;
            if (horizontal) {
                edge(buffer, pose.last().pose(),
                        cx + (float) Math.cos(a0) * radius, cy, cz + (float) Math.sin(a0) * radius,
                        cx + (float) Math.cos(a1) * radius, cy, cz + (float) Math.sin(a1) * radius,
                        red(colour), green(colour), blue(colour), alpha(colour));
            } else {
                edge(buffer, pose.last().pose(),
                        cx + (float) Math.cos(a0) * radius, cy + (float) Math.sin(a0) * radius, cz,
                        cx + (float) Math.cos(a1) * radius, cy + (float) Math.sin(a1) * radius, cz,
                        red(colour), green(colour), blue(colour), alpha(colour));
            }
        }
    }

    private static void edge(VertexConsumer buffer, Matrix4f matrix, float x1, float y1, float z1,
                             float x2, float y2, float z2, float r, float g, float b, float a) {
        vertex(buffer, matrix, x1, y1, z1, r, g, b, a);
        vertex(buffer, matrix, x2, y2, z2, r, g, b, a);
    }

    private static void vertex(VertexConsumer buffer, Matrix4f matrix, float x, float y, float z,
                               float r, float g, float b, float a) {
        buffer.addVertex(matrix, x, y, z).setColor(r, g, b, a).setNormal(0.0F, 1.0F, 0.0F);
    }

    /** The render type every structure uses. Depth-tested, translucent, texture-free. */
    static RenderType renderType() {
        return RenderType.lines();
    }

    private static float red(int colour) {
        return ((colour >> 16) & 0xFF) / 255.0F;
    }

    private static float green(int colour) {
        return ((colour >> 8) & 0xFF) / 255.0F;
    }

    private static float blue(int colour) {
        return (colour & 0xFF) / 255.0F;
    }

    private static float alpha(int colour) {
        int a = (colour >>> 24) & 0xFF;
        return a == 0 ? 1.0F : a / 255.0F;
    }
}
