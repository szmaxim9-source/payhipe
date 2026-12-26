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

import java.util.ArrayDeque;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PayHype implements ClientModInitializer {
    static final double MINIMUM = 100_000;

    // Anchored to the whole line, so players typing a fake message in chat don't trigger it.
    static final Pattern PAY = Pattern.compile(
        "^(\\.?[A-Za-z0-9_]{1,16}) (?:has )?paid you \\$\\s?([0-9][0-9,]*(?:\\.[0-9]+)?)\\s?([KMBTQ])?\\.?$",
        Pattern.CASE_INSENSITIVE);

    private static final class Alert {
        final String name;
        final double amount;
        final float power; // 0 at 100k, +1 for every 10x, no upper limit
        long start;
        int booms;
        volatile GameProfile profile;

        Alert(String name, double amount) {
            this.name = name;
            this.amount = amount;
            this.power = (float) Math.log10(amount / MINIMUM);
        }

        long length() { return (long) (10000 + 1200 * power); }
        int ticks, combo = 1;
        boolean slammed, roared;
        int coinSounds, launched, exploded, robotSounds;
        int rockets() { return (int) Math.min(7, 2 + power); }
    }

    private static final ArrayDeque<Alert> queue = new ArrayDeque<>();
    private static Alert current;
    private static long lastPay;
    private static int combo;
    private static final long SLAM = 2600; // when the count-up finishes

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) handle(message.getString());
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        HudRenderCallback.EVENT.register((ctx, counter) -> render(ctx));

        // /payhype 5m  -> preview an alert using your own head
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommandManager.literal("payhype")
                .then(ClientCommandManager.literal("stop").executes(c -> {
                    queue.clear();
                    current = null;
                    MinecraftClient.getInstance().getSoundManager().stopAll();
                    return 1;
                }))
                .then(
                ClientCommandManager.argument("amount", StringArgumentType.word()).executes(c -> {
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
        if (suffix != null) {
            amount *= Math.pow(1000, "KMBTQ".indexOf(suffix.toUpperCase()) + 1);
        }
        if (amount < MINIMUM) return;

        Alert a = new Alert(m.group(1), amount);
        PlayerListEntry entry = MinecraftClient.getInstance().getNetworkHandler() == null ? null
            : MinecraftClient.getInstance().getNetworkHandler().getPlayerListEntry(a.name);
        if (entry != null) a.profile = entry.getProfile();
        if (a.profile == null || a.profile.getProperties().isEmpty()) {
            // Not in the tab list (or no skin data): look the name up with Mojang.
            SkullBlockEntity.fetchProfileByName(a.name)
                .thenAccept(found -> found.ifPresent(p -> a.profile = p));
        }
        long now = System.currentTimeMillis();
        combo = now - lastPay < 60_000 ? combo + 1 : 1; // payments within a minute chain
        lastPay = now;
        a.combo = combo;
        queue.add(a);
    }

    private void tick(MinecraftClient client) {
        long now = System.currentTimeMillis();
        if (current != null && now - current.start > current.length()) current = null;
        if (current == null) {
            current = queue.poll();
            if (current == null) return;
            current.start = now;
            sound("intro", 1f);
        }
        long ms = now - current.start;
        // rising ticks while the number counts up
        if (ms < SLAM && ms > 600 && ms > 600 + current.ticks * 100L) {
            current.ticks++;
            sound("tick", 0.6f + current.ticks * 0.06f);
        }
        if (ms >= SLAM && !current.slammed) {
            current.slammed = true;
            sound("airhorn", Math.min(1.6f, 0.95f + 0.05f * current.combo));
            sound("explode", 0.7f);
            sound("beat", 1f);
            sound("cheer", 1f);
        }
        if (current.power >= 2 && ms > 3600 && !current.roared) {
            current.roared = true;
            sound("roar", 1f);
        }
        if (ms > 600 && current.booms == 0) {
            current.booms = 1;
            sound("fanfare", 1f);
            if (current.power >= 2) sound("jackpot", 1f);   // $10M+
        }
        if (ms > 900 + current.coinSounds * 2400L && ms < current.length() - 1500) {
            current.coinSounds++;
            sound("coins", 0.9f + (float) Math.random() * 0.2f);
        }
        if (ms > 1200 + current.robotSounds * 3000L && ms < current.length() - 2000) {
            current.robotSounds++;
            sound("robot", 0.95f + (float) Math.random() * 0.1f);
        }
        // one launch sound per rocket, then one explosion when it bursts
        if (current.launched < current.rockets() && ms > 1500 + current.launched * 700L) {
            current.launched++;
            sound("rocket", 0.9f + (float) Math.random() * 0.2f);
        }
        if (current.exploded < current.rockets() && ms > 2900 + current.exploded * 700L) {
            current.exploded++;
            sound("explode", 0.9f + (float) Math.random() * 0.2f);
        }
    }

    private static void sound(String id, float pitch) {
        MinecraftClient.getInstance().getSoundManager().play(PositionedSoundInstance.master(
            SoundEvent.of(Identifier.of("payhype", id)), pitch, 1f));
    }

    /** Camera shake in degrees; strongest at the start, then fades. */
    public static float shake() {
        Alert a = current;
        if (a == null || a.start == 0) return 0;
        float t = (System.currentTimeMillis() - a.start) / 2500f;
        return t >= 1 ? 0 : Math.min(12f, 1.5f + 1.8f * a.power) * (1 - t);
    }

    private static int rgb(float hue, int alpha) {
        return (alpha << 24) | (MathHelper.hsvToRgb((hue % 1 + 1) % 1, 0.9f, 1f) & 0xFFFFFF);
    }

    private void render(DrawContext ctx) {
        Alert a = current;
        if (a == null) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        long ms = System.currentTimeMillis() - a.start;
        float t = ms / 1000f, p = a.power;
        int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();
        float hue = p < 1 ? 0.33f : p < 2 ? 0.13f : p < 3 ? 0.83f : t * (0.3f + p / 10);
        var m = ctx.getMatrices();

        m.push();
        m.translate(0, 0, 500);

        // Opening flash and pulsing border
        if (ms < 400) ctx.fill(0, 0, w, h, rgb(hue, (int) (140 * (1 - ms / 400f))));
        int edge = (int) (4 + 4 * p + 3 * Math.sin(t * 12));
        int c = rgb(hue, 150);
        ctx.fill(0, 0, w, edge, c);
        ctx.fill(0, h - edge, w, h, c);
        ctx.fill(0, edge, edge, h - edge, c);
        ctx.fill(w - edge, edge, w, h - edge, c);

        // Money confetti (capped so your FPS survives)
        Random r = new Random(a.start);
        int count = (int) Math.min(900, 80 + 120 * p);
        for (int i = 0; i < count; i++) {
            float x = r.nextFloat() * w, speed = 40 + r.nextFloat() * (100 + 40 * p);
            float y = (r.nextFloat() * h + speed * t) % h;
            int size = 2 + r.nextInt(3 + (int) Math.min(5, p));
            int col = p >= 2 ? rgb(r.nextFloat() + t, 255) : rgb(hue + r.nextFloat() * 0.1f, 255);
            ctx.fill((int) x, (int) y, (int) x + size, (int) y + size, col);
        }

        fx(ctx, a, ms, w, h);

        // Spinning rays behind the head
        float cx = w / 2f + (float) (Math.random() - 0.5) * shake() * 3;
        float cy = h * 0.4f + (float) (Math.random() - 0.5) * shake() * 3;
        int rays = (int) Math.min(48, 10 + 6 * p);
        for (int i = 0; i < rays; i++) {
            m.push();
            m.translate(cx, cy, 0);
            m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(i * 360f / rays + t * (40 + 20 * p)));
            ctx.fill(0, -3, w, 3, rgb(hue + (p >= 3 ? (float) i / rays : 0), 70));
            m.pop();
        }

        // Head: slams in, then pulses
        float pop = ms < 300 ? 3 - 2 * ms / 300f : 1 + 0.08f * (float) Math.sin(t * 10);
        int head = (int) Math.min(h * 0.4f, 48 + 14 * p);
        SkinTextures skin = a.profile != null
            ? mc.getSkinProvider().getSkinTextures(a.profile)
            : DefaultSkinHelper.getSkinTextures(new GameProfile(new java.util.UUID(0, 0), a.name));
        m.push();
        m.translate(cx, cy, 0);
        m.scale(pop, pop, 1);
        if (p >= 2) m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) Math.sin(t * 6) * Math.min(25, 5 * p)));
        ctx.fill(-head / 2 - 4, -head / 2 - 4, head / 2 + 4, head / 2 + 4, rgb(hue, 255));
        PlayerSkinDrawer.draw(ctx, skin, -head / 2, -head / 2, head);
        m.pop();

        text(ctx, a.name + " PAID YOU", cx, cy + head / 2f + 16, 2f, 0xFFFFFFFF, w);
        text(ctx, "$" + pretty(a.amount * (1 - Math.pow(1 - Math.min(1, Math.max(0, (ms - 600) / (double) (SLAM - 600))), 3))), cx, cy + head / 2f + 44,
             (3f + 0.7f * p) * pop, rgb(hue, 255), w);
        rockets(ctx, a, ms, w, h);
        if (ms >= SLAM) {
            float since = (ms - SLAM) / 1000f;
            if (since < 0.35f) ctx.fill(0, 0, w, h, ((int) (170 * (1 - since / 0.35f)) << 24) | 0xFFFFFF);
            String title = p >= 4 ? "GODLY PAY" : p >= 3 ? "LEGENDARY PAY" : p >= 2 ? "INSANE PAY"
                         : p >= 1 ? "MEGA PAY" : "BIG PAY";
            float slam = 1 + Math.max(0, 0.3f - since) * 8;
            text(ctx, "§l" + title, cx, h * 0.09f + 8, 4f * slam, rgb(t * 0.8f, 255), w);
        }
        if (a.combo > 1) {
            text(ctx, "§lCOMBO x" + a.combo, w * 0.84f, h * 0.24f,
                 2.2f + 0.3f * (float) Math.sin(t * 9), rgb(0.08f, 255), w / 3);
        }
        m.pop();
    }

    // Pixel art: O outline, G gold, L shine, S shade, R red, W white, B blue, F fire, Y flame
    private static final String[] HAND = {
        "...OO.OO.OO.....", "..OLGOLGOLGO....", "..OLGOLGOLGOOO..", "..OLGOLGOLGOLGO.",
        "..OLGOLGOLGOLGO.", "..OLGGGGGGGGLGO.", "OOOLGGGGGGGGGGO.", "OLGOLGGGGGGGGGO.",
        "OLGGLGGGGGGGGSO.", ".OGGGGGGGGGGGSO.", "..OGGGGGGGGGSO..", "...OGGGGGGGSO...",
        "....OSSSSSSO....", "....OLGGGGSO....", "....OLGGGGSO....", "....OOOOOOOO...."};
    private static final String[] ROCKET = {
        "....OO....", "...ORRO...", "..ORRRRO..", "..OWWWWO..", "..OWBBWO..", "..OWBBWO..",
        "..OWWWWO..", ".OROWWORO.", "ORROWWORRO", "ORRORRORRO", "OOO.OO.OOO",
        "...FYYF...", "...FYYF...", "....FF...."};
    private static final String[] DROP = {
        "...O...", "..OLO..", "..OGO..", ".OLGGO.", "OLGGGSO", "OLGGGSO", ".OSSSO.", "..OOO.."};

    private static int pixel(char c) {
        return switch (c) {
            case 'O' -> 0xFF4A2A00; case 'G' -> 0xFFFFC61A; case 'L' -> 0xFFFFF29A;
            case 'S' -> 0xFFC98200; case 'R' -> 0xFFE8323C; case 'W' -> 0xFFF4F4F4;
            case 'B' -> 0xFF39B7FF; case 'F' -> 0xFFFF6A00; case 'Y' -> 0xFFFFE433;
            default -> 0;
        };
    }

    private static void art(DrawContext ctx, String[] rows, float x, float y, float size,
                            float angle, boolean mirror) {
        var m = ctx.getMatrices();
        m.push();
        m.translate(x, y, 0);
        m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(angle));
        m.scale(size, size, 1);
        m.translate(-rows[0].length() / 2f, -rows.length / 2f, 0);
        for (int r = 0; r < rows.length; r++)
            for (int c = 0; c < rows[r].length(); c++) {
                int col = pixel(rows[r].charAt(mirror ? rows[r].length() - 1 - c : c));
                if (col != 0) ctx.fill(c, r, c + 1, r + 1, col);
            }
        m.pop();
    }

    private static void coin(DrawContext ctx, float x, float y, int rad, float spin) {
        int half = Math.max(1, (int) (rad * Math.abs(Math.cos(spin)))); // looks like it flips
        int ix = (int) x, iy = (int) y;
        ctx.fill(ix - half, iy - rad + 2, ix + half, iy + rad - 2, 0xFFC98200);
        ctx.fill(ix - half + 1, iy - rad, ix + half - 1, iy + rad, 0xFFC98200);
        ctx.fill(ix - half + 1, iy - rad + 2, ix + half - 1, iy + rad - 2, 0xFFFFD633);
        ctx.fill(ix - 1, iy - rad / 2, ix + 1, iy + rad / 2, 0xFFFFF29A);
    }

    private void fx(DrawContext ctx, Alert a, long ms, int w, int h) {
        float t = ms / 1000f, p = a.power;
        Random r = new Random(a.start + 1);

        // Lightning ($1M+), slow enough not to strobe
        if (p >= 1 && ms % 900 < 140) {
            Random l = new Random(a.start + ms / 900);
            float x = l.nextFloat() * w;
            for (int y = 0; y < h * 0.75f; y += 14) {
                float nx = x + l.nextInt(31) - 15;
                ctx.fill((int) Math.min(x, nx), y, (int) Math.max(x, nx) + 3, y + 3, 0xFFFFFFAA);
                ctx.fill((int) nx, y, (int) nx + 3, y + 14, 0xFFFFFFAA);
                x = nx;
            }
        }

        // Gold shockwave rings
        for (int i = 0; i < 3; i++) {
            float k = (t * 0.8f + i / 3f) % 1;
            for (int j = 0; j < 72; j++) {
                double ang = j * Math.PI / 36;
                int x = (int) (w / 2f + Math.cos(ang) * k * w * 0.6);
                int y = (int) (h * 0.4f + Math.sin(ang) * k * w * 0.6);
                ctx.fill(x - 2, y - 2, x + 2, y + 2, ((int) (220 * (1 - k)) << 24) | 0xFFD633);
            }
        }

        // Falling gold drops
        int drops = (int) Math.min(45, 10 + 7 * p);
        for (int i = 0; i < drops; i++) {
            float x = r.nextFloat() * w, v = 90 + r.nextFloat() * 120;
            float y = (r.nextFloat() * h + v * t) % (h + 30) - 15;
            art(ctx, DROP, x, y, 1.5f + r.nextFloat() * 1.5f, 0, false);
        }

        // Coin fountains from both bottom corners
        int coins = (int) Math.min(140, 40 + 20 * p);
        for (int i = 0; i < coins; i++) {
            float life = (t + r.nextFloat() * 2) % 2;
            float vx = (0.1f + r.nextFloat() * 0.4f) * w, vy = (1.0f + r.nextFloat() * 0.8f) * h;
            float x = i % 2 == 0 ? vx * life : w - vx * life;
            float y = h - vy * life + 0.8f * h * life * life;
            coin(ctx, x, y, 4 + r.nextInt(4), t * 8 + i);
        }

        // Sweeping club lights after the slam
        if (ms >= SLAM) {
            for (int i = 0; i < 6; i++) {
                var mat = ctx.getMatrices();
                mat.push();
                mat.translate(w * (i + 0.5f) / 6, -5, 0);
                mat.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(90 + 35 * (float) Math.sin(t * 2 + i)));
                ctx.fill(0, -9, h, 9, rgb(i / 6f + t * 0.3f, 45));
                ctx.fill(0, -3, h, 3, rgb(i / 6f + t * 0.3f, 60));
                mat.pop();
            }
        }
        chest(ctx, w / 2, h - 8, ms, t, h);
        if (p >= 2 && ms > 3600) dragon(ctx, (ms - 3600) / 1000f, w, h);

        // Robots march in, dance and fire lasers
        float march = Math.min(1, ms / 1400f);
        float unit = h / 190f;
        float floor = h - 6;
        float bob = (float) Math.abs(Math.sin(t * 6)) * 5;
        robot(ctx, MathHelper.lerp(march, -60f, w * 0.29f), floor - bob, unit, t, 0xFF3FA9F5);
        robot(ctx, MathHelper.lerp(march, w + 60f, w * 0.71f), floor - bob, unit, t + 0.5f, 0xFFE8475A);
        if (p >= 1) { // $1M+: jetpack robots fly across
            float fly = (t * 0.22f) % 1;
            robot(ctx, fly * (w + 120) - 60, h * 0.22f + (float) Math.sin(t * 4) * 12, unit * 0.65f, t, 0xFF9B5CFF);
            if (p >= 2) robot(ctx, w + 60 - fly * (w + 120), h * 0.58f + (float) Math.cos(t * 4) * 12, unit * 0.65f, t, 0xFF35D07F);
        }

        // Giant golden hands rise up and wave
        float rise = Math.min(1, ms / 700f);
        float size = h / 42f * (1 + Math.min(0.6f, p * 0.12f));
        float wave = (float) Math.sin(t * 7) * 14;
        float y = h + size * 8 - rise * size * 15 + (float) Math.sin(t * 5) * 6;
        art(ctx, HAND, w * 0.13f, y, size, wave, false);
        art(ctx, HAND, w * 0.87f, y, size, -wave, true);
    }

    /** A box with cut corners, dark outline, highlight and shadow. */
    private static void box(DrawContext ctx, int x, int y, int bw, int bh, int color) {
        ctx.fill(x + 1, y - 1, x + bw - 1, y + bh + 1, 0xFF10131A);
        ctx.fill(x - 1, y + 1, x + bw + 1, y + bh - 1, 0xFF10131A);
        ctx.fill(x, y, x + bw, y + bh, color);
        ctx.fill(x + 1, y + 1, x + bw - 1, y + 3, 0x70FFFFFF);
        ctx.fill(x + 1, y + bh - 3, x + bw - 1, y + bh, 0x50000000);
        ctx.fill(x + bw - 3, y + 1, x + bw, y + bh - 1, 0x30000000);
    }

    /** Draws a robot standing with its feet at (x, y). */
    private static void robot(DrawContext ctx, float x, float y, float size, float t, int color) {
        var m = ctx.getMatrices();
        int steel = 0xFFB9C3D0, dark = 0xFF5B6575;
        float swing = (float) Math.sin(t * 6);
        m.push();
        m.translate(x, y, 0);
        m.scale(size, size, 1);
        for (int side = -1; side <= 1; side += 2) {
            int lift = (int) Math.max(0, side * swing * 4);
            box(ctx, side * 8 - 4, -16 - lift, 8, 12, dark);
            box(ctx, side * 8 - 6, -5 - lift, 12, 5, color);
            // waving arms
            m.push();
            m.translate(side * 18, -40, 0);
            m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(side * (-110 + 45 * (float) Math.sin(t * 8 + side))));
            box(ctx, -3, 0, 7, 16, steel);
            box(ctx, -5, 15, 11, 8, color);
            m.pop();
        }
        box(ctx, -17, -44, 34, 29, color);                 // body
        box(ctx, -11, -38, 22, 17, 0xFF1C2230);            // chest screen
        var font = MinecraftClient.getInstance().textRenderer;
        ctx.drawCenteredTextWithShadow(font, "$", 0, -34, 0xFFFFD633);
        box(ctx, -4, -49, 8, 5, dark);                     // neck
        box(ctx, -20, -72, 40, 23, steel);                 // head
        box(ctx, -23, -66, 4, 10, color);
        box(ctx, 19, -66, 4, 10, color);
        box(ctx, -15, -67, 30, 11, 0xFF10131A);            // visor
        int eye = rgb(t * 0.7f, 255);
        ctx.fill(-11, -65, -4, -58, eye);
        ctx.fill(4, -65, 11, -58, eye);
        ctx.fill(-9, -64, -7, -62, 0xFFFFFFFF);
        ctx.fill(6, -64, 8, -62, 0xFFFFFFFF);
        for (int i = -8; i < 8; i += 4) ctx.fill(i, -54, i + 2, -51, dark); // mouth
        box(ctx, -1, -80, 3, 8, dark);                     // antenna
        box(ctx, -3, -86, 7, 7, eye);
        // eye lasers, in short bursts
        if (t % 1.5f < 0.5f) {
            for (int side = -1; side <= 1; side += 2) {
                m.push();
                m.translate(side * 7, -62, 0);
                m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(-90 + side * (25 + 20 * swing)));
                ctx.fill(0, -3, 260, 3, 0x60FF2040);
                ctx.fill(0, -1, 260, 1, 0xFFFFD0D0);
                m.pop();
            }
        }
        m.pop();
    }

    /** Treasure chest that bursts open with gems when the count-up ends. */
    private static void chest(DrawContext ctx, int x, int floor, long ms, float t, int h) {
        boolean open = ms >= SLAM;
        int jitter = open ? 0 : (int) (Math.sin(t * 50) * 3 * ms / SLAM); // rattles harder and harder
        x += jitter;
        if (open) {
            Random r = new Random(99);
            for (int i = 0; i < 40; i++) {
                float life = ((ms - SLAM) / 1000f + r.nextFloat()) % 1.2f;
                int gx = (int) (x + (r.nextFloat() - 0.5f) * 260 * life);
                int gy = (int) (floor - 30 - (h * 0.6f * life - h * 0.35f * life * life));
                int col = rgb(r.nextFloat(), 255);
                ctx.fill(gx - 2, gy - 5, gx + 2, gy + 5, col);
                ctx.fill(gx - 4, gy - 2, gx + 4, gy + 2, col);
                ctx.fill(gx - 2, gy - 3, gx, gy - 1, 0xFFFFFFFF);
            }
        }
        box(ctx, x - 28, floor - 24, 56, 24, 0xFF8A4B1F);
        box(ctx, x - 28, floor - (open ? 52 : 38), 56, 13, 0xFFA55E29);
        if (open) ctx.fill(x - 26, floor - 29, x + 26, floor - 24, 0xFFFFE433);
        ctx.fill(x - 20, floor - 24, x - 15, floor, 0xFFFFC61A);
        ctx.fill(x + 15, floor - 24, x + 20, floor, 0xFFFFC61A);
        box(ctx, x - 5, floor - 26, 10, 11, 0xFFFFD633);
    }

    /** A golden dragon that snakes across the screen. */
    private static void dragon(DrawContext ctx, float age, int w, int h) {
        float headX = (age * w * 0.28f) % (w + 500) - 40;
        for (int i = 22; i >= 0; i--) {
            int x = (int) (headX - i * 13);
            int y = (int) (h * 0.27f + Math.sin(age * 4 - i * 0.45f) * 28);
            int s = i == 0 ? 15 : Math.max(4, 12 - i / 3);
            if (i == 4) { // flapping wings
                int flap = (int) (Math.sin(age * 9) * 34);
                for (int k = 0; k < 12; k++) {
                    int wy = y - flap * k / 12;
                    ctx.fill(x - k * 5 - 6, wy - 12 + k, x - k * 5, wy + 6, 0xE0FF7A1A);
                }
            }
            box(ctx, x - s, y - s, s * 2, s * 2, i % 2 == 0 ? 0xFFFFC61A : 0xFFE09400);
            if (i == 0) {
                box(ctx, x + 10, y - 3, 16, 12, 0xFFFFC61A);
                ctx.fill(x + 3, y - 8, x + 9, y - 3, 0xFFFF2020);
                ctx.fill(x - 10, y - 26, x - 5, y - 15, 0xFFFFF29A);
                ctx.fill(x + 1, y - 24, x + 6, y - 15, 0xFFFFF29A);
                for (int f = 0; f < 14; f++) { // fire breath
                    int fx = x + 28 + f * 7;
                    int spread = 2 + f;
                    ctx.fill(fx, y + 3 - spread + (int) (Math.sin(age * 30 + f) * 4), fx + 8,
                             y + 3 + spread, f < 6 ? 0xD0FFE433 : 0x90FF5A00);
                }
            }
        }
    }

    private void rockets(DrawContext ctx, Alert a, long ms, int w, int h) {
        for (int i = 0; i < a.rockets(); i++) {
            float age = (ms - 1500 - i * 700L) / 1000f;
            if (age < 0) continue;
            Random r = new Random(a.start + 31L * i);
            float from = r.nextFloat() * w;
            float to = w * (0.15f + 0.7f * r.nextFloat()), top = h * (0.1f + 0.25f * r.nextFloat());
            if (age < 1.4f) {
                float k = age / 1.4f;
                for (int j = 14; j >= 1; j--) { // smoke and fire trail
                    float q = Math.max(0, k - j * 0.025f);
                    int sx = (int) MathHelper.lerp(q, from, to), sy = (int) MathHelper.lerp(q, h + 30f, top);
                    int s = 2 + j / 3;
                    ctx.fill(sx - s, sy + 14, sx + s, sy + 14 + s * 2, j < 6 ? 0xC0FF8C00 : 0x70BBBBBB);
                }
                float angle = (float) Math.toDegrees(Math.atan2(to - from, h + 30 - top));
                art(ctx, ROCKET, MathHelper.lerp(k, from, to), MathHelper.lerp(k, h + 30f, top), 3, angle, false);
            } else if (age < 2.8f) {
                float k = age - 1.4f;
                float hue = r.nextFloat();
                for (int j = 0; j < 70; j++) {
                    double ang = r.nextDouble() * Math.PI * 2;
                    float d = (40 + r.nextFloat() * 110) * (1 - (float) Math.exp(-3 * k));
                    int x = (int) (to + Math.cos(ang) * d), y = (int) (top + Math.sin(ang) * d + 40 * k * k);
                    ctx.fill(x, y, x + 3, y + 3, rgb(j % 3 == 0 ? 0.13f : hue, (int) (255 * (1 - k / 1.4f))));
                }
            }
        }
    }

    private static void text(DrawContext ctx, String s, float x, float y, float scale, int color, int screenW) {
        var font = MinecraftClient.getInstance().textRenderer;
        scale = Math.min(scale, (screenW - 20f) / font.getWidth(s));
        var m = ctx.getMatrices();
        m.push();
        m.translate(x, y, 0);
        m.scale(scale, scale, 1);
        ctx.drawCenteredTextWithShadow(font, s, 0, -4, color);
        m.pop();
    }

    private static String pretty(double v) {
        return String.format(java.util.Locale.US, "%,.0f", v);
    }
}
