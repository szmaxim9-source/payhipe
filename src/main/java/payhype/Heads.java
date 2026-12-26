package payhype;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.util.Identifier;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Paints a player's face over the block texture sheet, and puts the original back afterwards.
 * Only your own screen changes. Transparency is kept, so glass and plants keep their shape.
 */
final class Heads {
    private record Level(int width, int height, ByteBuffer original) {}
    private static final List<Level> saved = new ArrayList<>();
    private static int atlasId = -1;

    static boolean active() { return atlasId != -1; }

    private static int glId(Identifier id) {
        return MinecraftClient.getInstance().getTextureManager().getTexture(id).getGlId();
    }

    private static int size(int level, int what) {
        return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, what);
    }

    private static void pixelDefaults() {
        for (int key : new int[]{GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS, GL11.GL_PACK_SKIP_PIXELS,
                GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_SKIP_PIXELS}) {
            GL11.glPixelStorei(key, 0);
        }
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
    }

    private static ByteBuffer read(int level, int width, int height) {
        ByteBuffer b = MemoryUtil.memAlloc(width * height * 4);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, level, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        return b;
    }

    private static void write(int level, int width, int height, ByteBuffer pixels) {
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, level, 0, 0, width, height,
            GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
    }

    static void apply(Identifier skin) {
        if (active()) return;
        pixelDefaults();

        // cut the 8x8 face (plus the hat layer) out of the skin
        GlStateManager._bindTexture(glId(skin));
        int sw = size(0, GL11.GL_TEXTURE_WIDTH), sh = size(0, GL11.GL_TEXTURE_HEIGHT);
        if (sw < 64 || sh < 32) return;
        ByteBuffer s = read(0, sw, sh);
        int[][] face = new int[64][3];
        int unit = sw / 64;
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) {
                int base = ((8 + y) * unit * sw + (8 + x) * unit) * 4;
                int hat = ((8 + y) * unit * sw + (40 + x) * unit) * 4;
                int from = (s.get(hat + 3) & 255) > 127 ? hat : base;
                for (int c = 0; c < 3; c++) face[y * 8 + x][c] = s.get(from + c) & 255;
            }
        MemoryUtil.memFree(s);

        int atlas = glId(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE);
        GlStateManager._bindTexture(atlas);
        for (int level = 0; level <= 4; level++) {
            int w = size(level, GL11.GL_TEXTURE_WIDTH), h = size(level, GL11.GL_TEXTURE_HEIGHT);
            if (w == 0 || h == 0) break;
            ByteBuffer original = read(level, w, h);
            ByteBuffer changed = MemoryUtil.memAlloc(w * h * 4);
            int tile = Math.max(1, 16 >> level); // one block face on this mipmap level
            int[] colors = new int[tile * tile * 3];
            int[] count = new int[tile * tile];
            int step = Math.max(8, tile);
            for (int y = 0; y < step; y++)
                for (int x = 0; x < step; x++) {
                    int at = (y * tile / step) * tile + x * tile / step;
                    for (int c = 0; c < 3; c++) colors[at * 3 + c] += face[(y * 8 / step) * 8 + x * 8 / step][c];
                    count[at]++;
                }
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int i = (y * w + x) * 4, at = (y % tile) * tile + x % tile;
                    for (int c = 0; c < 3; c++) changed.put(i + c, (byte) (colors[at * 3 + c] / count[at]));
                    changed.put(i + 3, original.get(i + 3));
                }
            write(level, w, h, changed);
            MemoryUtil.memFree(changed);
            saved.add(new Level(w, h, original));
        }
        atlasId = atlas;
    }

    static void restore() {
        if (!active()) return;
        // after a resource reload the sheet is new and already correct
        if (glId(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE) == atlasId) {
            pixelDefaults();
            GlStateManager._bindTexture(atlasId);
            for (int level = 0; level < saved.size(); level++) {
                Level l = saved.get(level);
                if (size(level, GL11.GL_TEXTURE_WIDTH) == l.width() && size(level, GL11.GL_TEXTURE_HEIGHT) == l.height()) {
                    write(level, l.width(), l.height(), l.original());
                }
            }
        }
        saved.forEach(l -> MemoryUtil.memFree(l.original()));
        saved.clear();
        atlasId = -1;
    }
}
