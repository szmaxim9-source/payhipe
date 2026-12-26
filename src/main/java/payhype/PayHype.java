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

        long length() { return (long) (5000 + 1200 * power); }
    }

    private static final ArrayDeque<Alert> queue = new ArrayDeque<>();
    private static Alert current;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) handle(message.getString());
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        HudRenderCallback.EVENT.register((ctx, counter) -> render(ctx));

        // /payhype 5m  -> preview an alert using your own head
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommandManager.literal("payhype").then(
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
        queue.add(a);
    }

    private void tick(MinecraftClient client) {
        long now = System.currentTimeMillis();
        if (current != null && now - current.start > current.length()) current = null;
        if (current == null) {
            current = queue.poll();
            if (current == null) return;
            current.start = now;
            sound("ui.toast.challenge_complete", 1f);
            sound("entity.generic.explode", 0.8f);
            sound("entity.player.levelup", 0.7f);
            if (current.power >= 1) sound("entity.lightning_bolt.thunder", 1f);   // $1M+
            if (current.power >= 2) sound("entity.ender_dragon.growl", 1f);       // $10M+
            if (current.power >= 3) sound("entity.wither.spawn", 1f);             // $100M+
            if (current.power >= 4) sound("entity.ender_dragon.death", 1f);       // $1B+
        }
        // Repeating fireworks, faster for bigger payments
        long every = Math.max(100, (long) (600 / (1 + current.power)));
        if (now - current.start > current.booms * every && now - current.start < current.length() - 1000) {
            current.booms++;
            sound("entity.firework_rocket.large_blast", 0.8f + (float) Math.random() * 0.5f);
            if (current.booms % 3 == 0) sound("entity.firework_rocket.twinkle", 1f);
        }
    }

    private static void sound(String id, float pitch) {
        MinecraftClient.getInstance().getSoundManager().play(PositionedSoundInstance.master(
            SoundEvent.of(Identifier.ofVanilla(id)), pitch, 1f));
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
        text(ctx, "$" + pretty(a.amount), cx, cy + head / 2f + 44,
             (3f + 0.7f * p) * pop, rgb(hue, 255), w);
        m.pop();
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
