package payhype;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.block.entity.SkullBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;

import net.minecraft.client.render.RenderLayer;
import java.util.ArrayDeque;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PayHype implements ClientModInitializer {
    static final double MINIMUM = 100_000;   // full show
    static final double POPUP = 10_000;      // small popup only
    static final double[] TIERS = {1e5, 2.5e5, 5e5, 1e6, 2.5e6, 5e6, 1e7, 2.5e7, 5e7,
                                   1e8, 2.5e8, 5e8, 7.5e8, 1e9, 1.5e9, 2e9, 5e9, 1e10};
    // the scene each tier unlocks
    static final int[] SCENES = {0, 8, 9, 1, 10, 11, 2, 12, 13, 3, 14, 15, 16, 4, 5, 6, 7, 17};

    // Anchored to the whole line, so players typing a fake message in chat don't trigger it.
    static final Pattern PAY = Pattern.compile(
        "^(\\.?[A-Za-z0-9_]{1,16}) (?:has )?paid you \\$\\s?([0-9][0-9,]*(?:\\.[0-9]+)?)\\s?([KMBTQ])?\\.?$",
        Pattern.CASE_INSENSITIVE);

    private static final int[] ADVANCE = {30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30,36,30,30,57,30,30,30,30,30,30,30,27,30,27,30,57,34,50,53,59,57,56,47,57,54,30,30,30,30,30,30,30,64,58,66,63,48,48,66,63,28,51,61,43,79,65,68,55,68,57,54,52,61,63,90,62,59,52,30,30,30,30,67,30,59,59,53,59,54,33,59,59,28,28,54,28,90,59,56,59,59,39,49,37,59,55,75,52,55,44,30,30,30,30,30};
    private static final long SLAM = 2200, INTRO = 3200, SCENE = 3800, OUTRO = 1200;

    private static final class Alert {
        final String name;
        final double amount;
        final int tier;          // index into TIERS
        long start;
        int combo = 1, ticks, scene = -1;
        boolean slammed, burst, slam2;
        volatile GameProfile profile;

        Alert(String name, double amount) {
            this.name = name;
            this.amount = amount;
            int level = 0;
            while (level + 1 < TIERS.length && amount >= TIERS[level + 1]) level++;
            this.tier = level;
        }

        // the tier's own scene comes last, after up to three smaller ones
        int scenes() { return Math.min(4, tier + 1); }
        int id(int i) { return SCENES[tier - scenes() + 1 + i]; }
        /** When scene "wanted" starts, or -1 if this show doesn't have it. */
        long startOf(int wanted) {
            for (int i = 0; i < scenes(); i++) if (id(i) == wanted) return INTRO + i * SCENE;
            return -1;
        }
        long length() { return INTRO + scenes() * SCENE + OUTRO; }
    }

    private static final ArrayDeque<Alert> queue = new ArrayDeque<>();
    private static Alert current;
    private record Popup(Alert alert, long start) {}
    private static final java.util.List<Popup> popups = new java.util.ArrayList<>();
    private static long lastPay;
    private static int combo;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) handle(message.getString());
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        HudRenderCallback.EVENT.register((ctx, counter) -> render(ctx));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommandManager.literal("payhype")
                .then(ClientCommandManager.literal("stop").executes(c -> {
                    queue.clear();
                    current = null;
                    popups.clear();
                    MinecraftClient.getInstance().getSoundManager().stopAll();
                    return 1;
                }))
                .then(ClientCommandManager.argument("amount", StringArgumentType.word()).executes(c -> {
                    String me = c.getSource().getPlayer().getGameProfile().getName();
                    handle(me + " paid you $" + StringArgumentType.getString(c, "amount"));
                    return 1;
                }))));
    }

    static void handle(String raw) {
        Matcher m = PAY.matcher(raw.replaceAll("§.", "").trim());
        if (!m.matches()) return;
        double amount = Double.parseDouble(m.group(2).replace(",", ""));
        String suffix = m.group(3);
        if (suffix != null) amount *= Math.pow(1000, "KMBTQ".indexOf(suffix.toUpperCase()) + 1);
        if (amount < POPUP) return;

        Alert a = new Alert(m.group(1), amount);
        var net = MinecraftClient.getInstance().getNetworkHandler();
        PlayerListEntry entry = net == null ? null : net.getPlayerListEntry(a.name);
        if (entry != null) a.profile = entry.getProfile();
        if (a.profile == null || a.profile.getProperties().isEmpty()) {
            SkullBlockEntity.fetchProfileByName(a.name)
                .thenAccept(found -> found.ifPresent(p -> a.profile = p));
        }
        if (amount < MINIMUM) {
            popups.add(new Popup(a, System.currentTimeMillis()));
            if (popups.size() > 4) popups.remove(0);
            sound("pop", 1f);
            return;
        }
        long now = System.currentTimeMillis();
        combo = now - lastPay < 60_000 ? combo + 1 : 1;
        lastPay = now;
        a.combo = combo;
        queue.add(a);
    }

    /** From $100M, every block shows the sender's head while the show runs. */
    private static void heads(MinecraftClient mc) {
        Alert a = current;
        boolean wanted = a != null && a.amount >= 1e8 && mc.world != null
            && System.currentTimeMillis() - a.start >= SLAM
            && System.currentTimeMillis() - a.start < a.length() - 100;
        if (wanted && !Heads.active()) {
            SkinTextures skin = a.profile != null ? mc.getSkinProvider().getSkinTextures(a.profile)
                : DefaultSkinHelper.getSkinTextures(new GameProfile(new java.util.UUID(0, 0), a.name));
            Heads.apply(skin.texture());
        } else if (!wanted) {
            Heads.restore();
        }
    }

    private void tick(MinecraftClient client) {
        heads(client);
        long now = System.currentTimeMillis();
        if (current != null && now - current.start > current.length()) current = null;
        if (current == null) {
            current = queue.poll();
            if (current == null) return;
            current.start = now;
            sound("intro", 1f);
        }
        Alert a = current;
        long ms = now - a.start;
        if (ms > 600 && ms < SLAM && ms > 600 + a.ticks * 100L) {
            sound("tick", 0.6f + a.ticks++ * 0.07f);
        }
        if (ms >= SLAM && !a.slammed) {
            a.slammed = true;
            sound("airhorn", Math.min(1.6f, 0.95f + 0.05f * a.combo));
            sound("cheer", 1f);
        }
        if (ms < INTRO) return;
        int scene = (int) ((ms - INTRO) / SCENE);
        if (scene >= a.scenes()) return;
        if (scene != a.scene) {
            a.scene = scene;
            switch (a.id(scene)) {
                case 0, 8, 9 -> sound("coins", 1f);
                case 1 -> sound("rocket", 0.9f);
                case 2 -> sound("robot", 1f);
                case 3, 14 -> { sound("fanfare", 1f); sound("jackpot", 1f); }
                case 4 -> { sound("roar", 1f); sound("beat", 1f); }
                case 5 -> sound("intro", 0.7f);
                case 6 -> { sound("fanfare", 0.9f); sound("cheer", 1f); }
                case 7 -> { sound("ufo", 1f); sound("beat", 1.15f); }
                case 10 -> { sound("pop", 0.8f); sound("cheer", 1.1f); }
                case 11, 16 -> sound("jackpot", 1.2f);
                case 12 -> { sound("explode", 1.3f); sound("intro", 1.3f); }
                case 13 -> { sound("coins", 0.8f); sound("airhorn", 1f); }
                case 15 -> { sound("rocket", 0.6f); sound("airhorn", 1.3f); }
                default -> { sound("ufo", 0.6f); sound("beat", 0.9f); sound("jackpot", 0.8f); }
            }
        }
        int id = a.id(scene);
        long inScene = (ms - INTRO) % SCENE;
        if (id == 5 && !a.slam2 && inScene > 1700) {
            a.slam2 = true;
            sound("explode", 0.6f);
        }
        if (id == 1 && !a.burst && inScene > 1700) {
            a.burst = true;
            sound("explode", 1f);
        }
    }

    private static void sound(String id, float pitch) {
        MinecraftClient.getInstance().getSoundManager().play(PositionedSoundInstance.master(
            SoundEvent.of(Identifier.of("payhype", id)), pitch, 1f));
    }

    /** Short, soft shake at the title slam and at the rocket burst. */
    public static float shake() {
        Alert a = current;
        if (a == null || a.start == 0) return 0;
        long ms = System.currentTimeMillis() - a.start;
        long meteor = a.startOf(5), rocket = a.startOf(1);
        if (meteor >= 0 && ms >= meteor + 1700 && ms < meteor + 2500) return 10f * (1 - (ms - meteor - 1700) / 800f);
        long since = rocket >= 0 && ms >= rocket + 1700 ? ms - rocket - 1700 : ms - SLAM;
        if (since < 0 || since > 500) return 0;
        return (1.5f + Math.min(7, a.tier)) * (1 - since / 500f);
    }

    // ---------- drawing ----------

    private static int argb(int rgb, float alpha) {
        return ((int) (MathHelper.clamp(alpha, 0, 1) * 255) << 24) | (rgb & 0xFFFFFF);
    }

    /** Draws a texture centred on (x, y), rotated, tinted. */
    private static void img(DrawContext ctx, String name, float x, float y, float w, float h,
                            float degrees, int color) {
        if (w < 1 || h < 1 || (color >>> 24) < 4) return;
        var m = ctx.getMatrices();
        m.push();
        m.translate(x, y, 0);
        m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(degrees));
        m.scale(w / 256f, h / 256f, 1);
        ctx.drawTexture(RenderLayer::getGuiTextured, Identifier.of("payhype", "textures/" + name + ".png"),
            -128, -128, 0, 0, 256, 256, 256, 256, color);
        m.pop();
    }

    /** One letter from the 16 x 8 font sheet. */
    private static void glyph(DrawContext ctx, char c, float x, float y, float k, int color) {
        if ((color >>> 24) < 4 || k <= 0) return;
        var m = ctx.getMatrices();
        m.push();
        m.translate(x, y, 0);
        m.scale(k, k, 1);
        ctx.drawTexture(RenderLayer::getGuiTextured, Identifier.of("payhype", "textures/font.png"),
            -64, -64, (c % 16) * 128, (c / 16) * 128, 128, 128, 2048, 1024, color);
        m.pop();
    }

    private static void word(DrawContext ctx, String s, float x, float y, float size, int color, float maxWidth) {
        float total = 0;
        for (char c : s.toCharArray()) total += c < 128 ? ADVANCE[c] : 30;
        float k = Math.min(size / 82f, maxWidth / Math.max(1, total));
        float cur = x - total * k / 2;
        for (char c : s.toCharArray()) {
            int adv = c < 128 ? ADVANCE[c] : 30;
            if (c != ' ' && c < 128) {
                glyph(ctx, c, cur + adv * k / 2, y, k, color);
            }
            cur += adv * k;
        }
    }

    /** 0 to 1 with a little overshoot, for things that pop in. */
    private static float pop(float k) {
        k = MathHelper.clamp(k, 0, 1) - 1;
        return 1 + k * k * (2.7f * k + 1.7f);
    }

    private void render(DrawContext ctx) {
        popups(ctx);
        Alert a = current;
        if (a == null || a.start == 0) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        long ms = System.currentTimeMillis() - a.start;
        float t = ms / 1000f;
        float unit = ctx.getScaledWindowHeight() / 360f;       // layout is 360 units high
        float w = ctx.getScaledWindowWidth() / unit;
        float fade = MathHelper.clamp((a.length() - ms) / 500f, 0, 1);
        int white = argb(0xFFFFFF, fade);
        int accent = new int[]{0x46F07A, 0x7CF03C, 0xC8F028, 0xFFC928, 0xFF9B28, 0xFF6A6A, 0xFF4FD8, 0xD05BFF,
            0x9B6BFF, 0x38D9FF, 0x3CF0C8, 0xFF5A36, 0xFFD0F0, 0xFF3355, 0xFF8A14, 0xFFE45C, 0x9B6BFF, 0x66E0FF}[a.tier];

        var m = ctx.getMatrices();
        m.push();
        m.translate(0, 0, 500);
        m.scale(unit, unit, 1);

        ctx.fill(0, 0, (int) w + 1, 361, argb(0x080412, 0.45f * fade * Math.min(1, t * 3)));

        // the card starts in the middle and moves up to make room for the scenes
        float up = MathHelper.clamp((ms - INTRO + 400) / 500f, 0, 1);
        up = up * up * (3 - 2 * up);
        float cx = w / 2, cy = MathHelper.lerp(up, 150f, 82f);
        float appear = pop(t * 3);

        float cover = MathHelper.clamp((INTRO + 100 - ms) / 500f, 0, 1) * Math.min(1, t * 6);
        if (cover > 0) {
            ctx.fill(0, 0, (int) w + 1, 361, argb(0x12081F, cover));
            img(ctx, "rays", cx, 180, w * 1.8f, w * 1.8f, t * 20, argb(accent, 0.6f * cover));
            img(ctx, "glow", cx, cy, 520, 520, 0, argb(accent, cover));
        }

        img(ctx, "rays", cx, cy, 330, 330, t * 25, argb(accent, 0.55f * fade));
        img(ctx, "glow", cx, cy, 240, 240, 0, argb(accent, 0.8f * fade));

        float head = MathHelper.lerp(up, 170f, 76f) * appear;   // huge at first
        float half = MathHelper.lerp(up, 85f, 38f);
        SkinTextures skin = a.profile != null ? mc.getSkinProvider().getSkinTextures(a.profile)
            : DefaultSkinHelper.getSkinTextures(new GameProfile(new java.util.UUID(0, 0), a.name));
        if (head >= 2 && ms < a.length() - 100) {
            m.push();
            m.translate(cx, cy + (float) Math.sin(t * 3) * 3, 0);
            int b = (int) head / 2;
            ctx.fill(-b - 4, -b - 4, b + 4, b + 4, argb(accent, fade));
            ctx.fill(-b - 1, -b - 1, b + 1, b + 1, argb(0x140A20, fade));
            PlayerSkinDrawer.draw(ctx, skin, -b, -b, b * 2);
            m.pop();
        }

        word(ctx, a.name, cx, cy + half + 20, MathHelper.lerp(up, 34f, 25f) * appear, white, w * 0.8f);
        float count = MathHelper.clamp((ms - 600) / (float) (SLAM - 600), 0, 1);
        double shown = a.amount * (1 - Math.pow(1 - count, 3));
        float bump = ms > SLAM ? 1 + Math.max(0, 0.35f - (ms - SLAM) / 1000f) : 1;
        word(ctx, "$" + String.format(java.util.Locale.US, "%,.0f", shown), cx, cy + half + 54,
             (38 + Math.min(20, 2 * a.tier)) * bump * appear, argb(0xFFD633, fade), w * 0.9f);

        if (ms >= SLAM) {
            float k = (ms - SLAM) / 350f;
            String title = new String[]{"BIG PAY!", "NICE PAY!", "HUGE PAY!", "MEGA PAY!", "SUPER PAY!",
                "ULTRA PAY!", "INSANE PAY!", "CRAZY PAY!", "EPIC PAY!", "LEGENDARY!", "MYTHIC PAY!",
                "IMMORTAL PAY!", "DIVINE PAY!", "GODLY PAY!", "TITAN PAY!", "KING PAY!", "GALACTIC PAY!",
                "UNIVERSE PAY!"}[a.tier];
            word(ctx, title, cx, cy - half - 24, (30 + Math.min(20, 2 * a.tier)) * (1 + 2 * Math.max(0, 1 - k)),
                 argb(accent, fade * Math.min(1, k * 2)), w * 0.9f);
            float ring = (ms - SLAM) / 700f;
            if (ring < 1) img(ctx, "ring", cx, cy, 80 + 600 * ring, 80 + 600 * ring, 0, argb(accent, 1 - ring));
        }
        if (a.combo > 1) word(ctx, "COMBO x" + a.combo, w - 90, 40, 22, argb(0xFF8A2A, fade), 160);

        if (ms >= INTRO) {
            int scene = (int) ((ms - INTRO) / SCENE);
            float s = ((ms - INTRO) % SCENE) / (float) SCENE;   // 0..1 inside the scene
            if (scene < a.scenes()) scene(ctx, a, scene, s, t, w, white);
        }
        m.pop();
    }

    /** Small cards in the top right corner for 10k to 100k. */
    private static void popups(DrawContext ctx) {
        long now = System.currentTimeMillis();
        popups.removeIf(p -> now - p.start() > 3500);
        var mc = MinecraftClient.getInstance();
        int y = 8;
        for (Popup p : popups) {
            Alert a = p.alert();
            long ms = now - p.start();
            float in = Math.min(1, Math.min(ms, 3500 - ms) / 250f);
            String line = "$" + String.format(java.util.Locale.US, "%,.0f", a.amount);
            int width = 40 + Math.max(mc.textRenderer.getWidth(a.name), mc.textRenderer.getWidth(line));
            int x = ctx.getScaledWindowWidth() - (int) ((width + 8) * in);
            var m = ctx.getMatrices();
            m.push();
            m.translate(0, 0, 600);
            ctx.fill(x, y, x + width, y + 28, 0xE0140A20);
            ctx.fill(x, y, x + 2, y + 28, 0xFFFFD633);
            SkinTextures skin = a.profile != null ? mc.getSkinProvider().getSkinTextures(a.profile)
                : DefaultSkinHelper.getSkinTextures(new GameProfile(new java.util.UUID(0, 0), a.name));
            PlayerSkinDrawer.draw(ctx, skin, x + 7, y + 4, 20);
            ctx.drawTextWithShadow(mc.textRenderer, a.name, x + 33, y + 5, 0xFFFFFFFF);
            ctx.drawTextWithShadow(mc.textRenderer, line, x + 33, y + 16, 0xFFFFD633);
            m.pop();
            y += 32;
        }
    }

    /** One thing at a time. */
    private static void scene(DrawContext ctx, Alert a, int scene, float s, float t, float w, int white) {
        float cx = w / 2;
        float out = MathHelper.clamp(Math.min(s, 1 - s) * 7, 0, 1);
        out = out * out * (3 - 2 * out);                        // soft fade in and out
        int solid = argb(0xFFFFFF, out);
        white = solid;
        Random r = new Random(a.start + scene);
        switch (a.id(scene)) {
            case 0 -> { // golden coin rain
                for (int i = 0; i < 34; i++) {
                    float x = r.nextFloat() * w, delay = r.nextFloat() * 0.45f, size = 20 + r.nextFloat() * 24;
                    float k = (s - delay) * 2.2f;
                    if (k < 0 || k > 1.2f) continue;
                    float flip = Math.max(0.15f, Math.abs((float) Math.cos(t * 6 + i)));
                    img(ctx, "coin", x, -30 + k * k * 380, size * flip, size, 0, solid);
                }
            }
            case 1 -> { // one big rocket, then fireworks
                float fly = MathHelper.clamp(s / 0.45f, 0, 1);
                float tx = w * 0.78f, ty = 120;
                if (fly < 1) {
                    float x = MathHelper.lerp(fly, w * 0.1f, tx), y = MathHelper.lerp(fly * fly, 430f, ty);
                    float angle = (float) Math.toDegrees(Math.atan2(tx - w * 0.1f, (430 - ty) * Math.max(0.3f, 2 * fly)));
                    var m = ctx.getMatrices();
                    m.push();
                    m.translate(x, y, 0);
                    m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(angle));
                    img(ctx, "flame", 0, 80, 44, 100 + 14 * (float) Math.sin(t * 40), 0, white);
                    img(ctx, "rocket", 0, 0, 90, 135, 0, white);
                    m.pop();
                } else {
                    float k = (s - 0.45f) / 0.55f, spread = 1 - (float) Math.pow(1 - k, 3);
                    img(ctx, "glow", tx, ty, 340, 340, 0, argb(0xFFC050, 1 - k));
                    int[] colors = {0xFFE14A, 0xFF4FD8, 0x38D9FF};
                    for (int i = 0; i < 48; i++) {
                        float ang = i * 0.393f + i / 16 * 0.13f, d = (60 + 45 * (i / 16)) * spread;
                        img(ctx, "spark", tx + (float) Math.cos(ang) * d, ty + (float) Math.sin(ang) * d + 60 * k * k,
                            26 * (1 - k) + 6, 26 * (1 - k) + 6, t * 90, argb(colors[i / 16], 1 - k));
                    }
                }
            }
            case 2 -> { // one robot walks in, waves and fires its lasers
                float in = MathHelper.clamp(s / 0.25f, 0, 1);
                float x = MathHelper.lerp(1 - (1 - in) * (1 - in), -100f, w * 0.2f);
                float y = 272 - Math.abs((float) Math.sin(t * 6)) * 8;
                float tilt = (float) Math.sin(t * 6) * 4;
                img(ctx, "arm", x - 62, y + 12, 42, 84, 35, solid);
                float wave = -145 + (float) Math.sin(t * 9) * 25;
                double rad = Math.toRadians(wave);
                img(ctx, "arm", x + 56 - (float) Math.sin(rad) * 30, y + (float) Math.cos(rad) * 30, 42, 84, wave, solid);
                img(ctx, "robot", x, y, 150, 175, tilt, solid);
                if (s > 0.4f && s < 0.85f) {
                    float len = w - x;
                    for (int eye = -1; eye <= 1; eye += 2) {
                        var m = ctx.getMatrices();
                        m.push();
                        m.translate(x + eye * 16, y - 38, 0);
                        m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(12 + 9 * (float) Math.sin(t * 5)));
                        ctx.fill(0, -4, (int) len, 4, argb(0x20FFE0, 0.35f * out));
                        ctx.fill(0, -1, (int) len, 1, argb(0xE0FFFF, out));
                        m.pop();
                    }
                }
            }
            case 3 -> { // golden hand rises and throws coins
                float rise = pop(s * 3.5f);
                float y = 470 - 190 * rise;
                img(ctx, "glow", cx, y - 30, 380, 380, 0, argb(0xFFC928, 0.8f * out));
                for (int i = 0; i < 26; i++) {
                    float k = (t * 0.8f + r.nextFloat()) % 1, vx = (r.nextFloat() - 0.5f) * w * 0.9f;
                    if (s < 0.25f) continue;
                    img(ctx, "coin", cx + vx * k, y - 40 - 330 * k + 330 * k * k, 30, 30, k * 360, solid);
                }
                img(ctx, "hand_r", cx + w * 0.3f, y, 170, 238, -8 + 8 * (float) Math.sin(t * 5), solid);
                img(ctx, "hand_l", cx - w * 0.3f, y, 170, 238, 8 - 8 * (float) Math.sin(t * 5), solid);
            }
            case 4 -> { // the golden dragon
                float head = MathHelper.lerp(s, -150f, w + 420);
                float flap = (float) Math.sin(t * 8);
                for (int i = 16; i >= 1; i--) {
                    float x = head - 30 - i * 24, y = 282 + (float) Math.sin(t * 4 - i * 0.45f) * 28;
                    if (i == 4) img(ctx, "wing", x - 40, y - 50 - flap * 20, 190, 158 * (0.35f + 0.65f * flap * flap), 0, white);
                    float size = 72 - i * 2.8f;
                    img(ctx, "dragon_body", x, y, size, size, 0, white);
                }
                float y = 282 + (float) Math.sin(t * 4) * 28;
                for (int i = 0; i < 14; i++) { // fire breath
                    float k = (t * 2.2f + i / 14f) % 1;
                    img(ctx, "glow", head + 60 + k * 190, y + 12 + (r.nextFloat() - 0.5f) * 60 * k,
                        26 + 70 * k, 26 + 70 * k, 0, argb(k < 0.4f ? 0xFFE433 : 0xFF5A14, 1 - k));
                }
                img(ctx, "dragon_head", head, y, 138, 115, flap * 4, white);
            }
            case 5 -> { // 1.5B: a golden meteor crashes down
                float fall = MathHelper.clamp(s / 0.45f, 0, 1);
                float x = MathHelper.lerp(fall, -80f, cx), y = MathHelper.lerp(fall * fall, -80f, 280f);
                if (fall < 1) {
                    for (int i = 12; i >= 1; i--) {
                        float q = Math.max(0, fall - i * 0.025f);
                        img(ctx, "glow", MathHelper.lerp(q, -80f, cx), MathHelper.lerp(q * q, -80f, 280f),
                            140 - i * 8, 140 - i * 8, 0, argb(i < 5 ? 0xFFC428 : 0xFF4A14, 1 - i / 14f));
                    }
                    img(ctx, "meteor", x, y, 130, 130, t * 200, white);
                } else {
                    float k = (s - 0.45f) / 0.55f, spread = 1 - (float) Math.pow(1 - k, 3);
                    img(ctx, "glow", cx, 290, 700 * spread, 420 * spread, 0, argb(0xFFA014, 1 - k));
                    img(ctx, "ring", cx, 290, w * 1.4f * spread, 200 * spread, 0, argb(0xFFE45C, 1 - k));
                    for (int i = 0; i < 30; i++) {
                        float vx = (r.nextFloat() - 0.5f) * w, vy = 150 + r.nextFloat() * 220;
                        float size = 14 + r.nextFloat() * 26;
                        img(ctx, "meteor", cx + vx * k, 290 - vy * k + 380 * k * k, size, size, k * 500, solid);
                    }
                }
            }
            case 6 -> { // 2B: a huge crown lands on the sender's head
                float land = MathHelper.clamp(s / 0.4f, 0, 1);
                float y = MathHelper.lerp(pop(land), -120f, 22f);
                img(ctx, "rays", cx, 82, 700, 700, -t * 20, argb(0xFFE45C, 0.7f * out));
                img(ctx, "crown", cx, y, 120, 90, (float) Math.sin(t * 3) * 6, solid);
                for (int i = 0; i < 40; i++) {
                    float x = r.nextFloat() * w, k = (t * 0.25f + r.nextFloat()) % 1;
                    int[] colors = {0xFFE45C, 0xFF4FD8, 0x38D9FF, 0x46F07A};
                    ctx.fill((int) x, (int) (k * 360), (int) x + 5, (int) (k * 360) + 11, argb(colors[i % 4], out));
                }
                for (int i = 0; i < 12; i++) {
                    float size = 20 + 18 * (float) Math.abs(Math.sin(t * 4 + i));
                    img(ctx, "spark", r.nextFloat() * w, 40 + r.nextFloat() * 280, size, size, 0, solid);
                }
            }
            case 7 -> { // 5B: a UFO beams down money
                float x = cx + (float) Math.sin(t * 1.6f) * w * 0.28f;
                float y = MathHelper.lerp(pop(s * 3), -100f, 190f);
                for (int i = 0; i < 16; i++) { // tractor beam
                    int half = 20 + i * 6;
                    ctx.fill((int) x - half, (int) y + 30 + i * 9, (int) x + half, (int) y + 39 + i * 9,
                             argb(0x7CFFB0, 0.28f * out * (1 - i / 20f)));
                }
                for (int i = 0; i < 18; i++) {
                    float k = (t * 0.7f + i / 18f) % 1;
                    img(ctx, "coin", x + (r.nextFloat() - 0.5f) * (40 + 160 * k), y + 30 + k * 160,
                        26, 26, k * 360, solid);
                }
                img(ctx, "ufo", x, y, 190, 127, (float) Math.sin(t * 4) * 7, solid);
            }
            case 8 -> { // 250k: cash rain
                for (int i = 0; i < 26; i++) {
                    float x = r.nextFloat() * w, k = (s - r.nextFloat() * 0.45f) * 1.8f;
                    if (k < 0) continue;
                    float swing = (float) Math.sin(t * 4 + i);
                    img(ctx, "bill", x + swing * 25, -40 + k * 420, 70, 44, swing * 30, solid);
                }
            }
            case 9 -> { // 500k: money bags drop and bounce
                for (int i = 0; i < 5; i++) {
                    float k = MathHelper.clamp((s - i * 0.08f) * 3, 0, 1);
                    float bounce = (float) Math.abs(Math.sin(t * 7 + i)) * 14 * k;
                    img(ctx, "bag", w * (0.12f + 0.19f * i), MathHelper.lerp(k * k, -80f, 305f) - bounce,
                        90, 101, (float) Math.sin(t * 6 + i) * 8, solid);
                }
            }
            case 10 -> { // 2.5M: balloons float up
                int[] tints = {0xFFFFFF, 0x80B0FF, 0xFFFF70, 0x90FF90, 0xFF90FF};
                for (int i = 0; i < 16; i++) {
                    float x = r.nextFloat() * w, speed = 320 + r.nextFloat() * 280;
                    img(ctx, "balloon", x + (float) Math.sin(t * 2 + i) * 18, 430 - s * speed, 54, 90,
                        (float) Math.sin(t * 2 + i) * 8, argb(tints[i % 5], out));
                }
            }
            case 11 -> { // 5M: diamond fountain
                for (int i = 0; i < 30; i++) {
                    float k = (t * 0.7f + r.nextFloat()) % 1, vx = (r.nextFloat() - 0.5f) * w * 0.9f;
                    float size = 24 + r.nextFloat() * 28;
                    img(ctx, "gem", cx + vx * k, 370 - 560 * k + 540 * k * k, size, size * 0.87f, k * vx, solid);
                }
            }
            case 12 -> { // 25M: giant lightning bolts, one after another
                for (int i = 0; i < 6; i++) {
                    float k = (s - i * 0.13f) * 4;
                    if (k < 0 || k > 1) continue;
                    float x = w * (i % 2 == 0 ? 0.08f + 0.05f * i : 0.92f - 0.05f * i);
                    img(ctx, "glow", x, 220, 260, 420, 0, argb(0xFFF080, 1 - k));
                    img(ctx, "bolt", x, 200, 150, 340, 0, argb(0xFFFFFF, 1 - k * k));
                }
            }
            case 13 -> { // 50M: a treasure chest explodes with loot
                float y = MathHelper.lerp(pop(s * 3), 450f, 300f);
                if (s > 0.3f) {
                    img(ctx, "rays", cx, y - 30, 480, 480, t * 40, argb(0xFFE45C, out));
                    for (int i = 0; i < 40; i++) {
                        float k = (t * 0.9f + r.nextFloat()) % 1, vx = (r.nextFloat() - 0.5f) * w * 0.8f;
                        img(ctx, i % 3 == 0 ? "gem" : "coin", cx + vx * k, y - 30 - 320 * k + 300 * k * k,
                            28, 28, k * 300, solid);
                    }
                }
                float rattle = s < 0.3f ? (float) Math.sin(t * 50) * 8 : 0;
                img(ctx, "chest", cx + rattle, y, 180, 112, rattle / 2, solid);
            }
            case 14 -> { // 250M: a trophy rises
                float y = MathHelper.lerp(pop(s * 2.5f), 480f, 272f);
                img(ctx, "rays", cx, y, 560, 560, -t * 30, argb(0xFFC928, out));
                img(ctx, "trophy", cx, y, 160 * (0.9f + 0.1f * (float) Math.sin(t * 5)), 176, 0, solid);
                for (int i = 0; i < 14; i++) {
                    float size = 36 * (float) Math.abs(Math.sin(t * 4 + i));
                    img(ctx, "spark", cx + (r.nextFloat() - 0.5f) * 380, 190 + r.nextFloat() * 160, size, size, 0, solid);
                }
            }
            case 15 -> { // 500M: a sports car races past, trailing money
                float x = MathHelper.lerp(s, -200f, w + 220);
                for (int i = 0; i < 16; i++) {
                    float k = (t * 1.5f + i / 16f) % 1;
                    img(ctx, "bill", x - 80 - k * 280, 295 - (float) Math.sin(k * 3) * 90 * r.nextFloat(),
                        48, 30, k * 360, argb(0xFFFFFF, out * (1 - k)));
                }
                img(ctx, "car", x, 300 + (float) Math.sin(t * 30) * 2, 240, 120, 0, solid);
            }
            case 16 -> { // 750M: shooting stars
                for (int i = 0; i < 18; i++) {
                    float k = (s - r.nextFloat() * 0.6f) * 2.2f, from = r.nextFloat() * w;
                    if (k < 0 || k > 1.3f) continue;
                    float x = from + k * 300, y = -40 + k * 340;
                    for (int j = 6; j >= 1; j--)
                        img(ctx, "glow", x - j * 14, y - j * 16, 46 - j * 5, 46 - j * 5, 0, argb(0xFFE45C, out * (1 - j / 8f)));
                    img(ctx, "star", x, y, 46, 46, t * 240, solid);
                }
            }
            default -> { // 10B: a golden planet with coins in orbit
                float grow = pop(s * 2);
                for (int pass = 0; pass < 2; pass++) {
                    for (int i = 0; i < 24; i++) {
                        double ang = t * 1.8 + i * Math.PI / 12;
                        float depth = (float) Math.sin(ang);
                        if ((depth > 0) != (pass == 1)) continue;
                        float size = 26 + 10 * depth;
                        img(ctx, "coin", cx + (float) Math.cos(ang) * 230 * grow, 270 + depth * 60 * grow,
                            size, size, 0, solid);
                    }
                    if (pass == 0) {
                        img(ctx, "rays", cx, 270, 640, 640, t * 15, argb(0x66E0FF, 0.7f * out));
                        img(ctx, "planet", cx, 270, 250 * grow, 250 * grow, (float) Math.sin(t) * 8, solid);
                    }
                }
            }
        }
    }
}
