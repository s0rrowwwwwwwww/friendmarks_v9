package com.friendpings;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.Locale;

/** Переводит координаты метки в точку на экране и рисует значок поверх интерфейса. */
public class PingRenderer {
    private static final int[] COLORS = {
            0xFFFF5555, 0xFF55FF55, 0xFF55FFFF, 0xFFFFFF55, 0xFFFF55FF, 0xFFFFAA00, 0xFF77AAFF
    };

    private final Matrix4f matrix = new Matrix4f();
    private Vec3d camera;

    public void capture(WorldRenderContext context) {
        matrix.set(context.projectionMatrix()).mul(context.positionMatrix());
        camera = context.camera().getPos();
    }

    public void draw(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (camera == null || client.world == null || client.options.hudHidden) return;

        int width = context.getScaledWindowWidth();
        int height = context.getScaledWindowHeight();

        for (Ping ping : FriendPingsClient.PINGS.values()) {
            if (!FriendPingsClient.isVisible(client, ping)) continue;

            double dx = ping.x() - camera.x;
            double dy = ping.y() - camera.y;
            double dz = ping.z() - camera.z;
            Vector4f clip = matrix.transform(new Vector4f((float) dx, (float) dy, (float) dz, 1f));

            boolean inFront = clip.w > 0.05f;
            float nx = inFront ? clip.x / clip.w : clip.x;
            float ny = inFront ? clip.y / clip.w : clip.y;
            if (!inFront || Math.abs(nx) > 0.92f || Math.abs(ny) > 0.88f) {
                // метка вне экрана: прижимаем к краю в её сторону
                if (Math.abs(nx) < 1e-4f && Math.abs(ny) < 1e-4f) ny = -1f;
                float scale = Math.max(Math.abs(nx) / 0.92f, Math.abs(ny) / 0.88f);
                nx /= scale;
                ny /= scale;
            }
            int x = Math.round((nx + 1f) / 2f * width);
            int y = Math.round((1f - ny) / 2f * height);

            int color = COLORS[Math.floorMod(ping.from().toLowerCase(Locale.ROOT).hashCode(), COLORS.length)];
            diamond(context, x, y, 5, 0xFF000000);
            diamond(context, x, y, 3, color);

            String label = ping.from() + " " + Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz)) + "м";
            int half = client.textRenderer.getWidth(label) / 2;
            int tx = Math.max(half + 2, Math.min(width - half - 2, x));
            int ty = y + 20 > height ? y - 17 : y + 8;
            context.fill(tx - half - 2, ty - 2, tx + half + 2, ty + 10, 0x90000000);
            context.drawCenteredTextWithShadow(client.textRenderer, label, tx, ty, color);
        }
    }

    private static void diamond(DrawContext context, int x, int y, int radius, int color) {
        for (int row = -radius; row <= radius; row++) {
            int w = radius - Math.abs(row);
            context.fill(x - w, y + row, x + w + 1, y + row + 1, color);
        }
    }
}
