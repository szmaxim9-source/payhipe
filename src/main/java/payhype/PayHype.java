package payhype;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.random.Random;
import com.mojang.brigadier.arguments.StringArgumentType;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PayHype - High quality, realistic single-animation payment hype for Minecraft 1.21.4 Fabric.
 * Smooth easing, layered particles, improved rocket explosion, fullscreen intro, progressive tiers.
 */
public class PayHype implements ClientModInitializer {

    private static final Pattern PAY_PATTERN = Pattern.compile(
            "(?i)\\[?([\\w\\d_]+)\\]?\\s+paid you\\s+\\$?\\s*([\\d.,]+)\\s*([kKmMbBtT]?)",
            Pattern.CASE_INSENSITIVE
    );

    private static Animation current = null;
    private static final List<Particle> particles = new ArrayList<>();
    private static final Random random = Random.create();

    // Camera shake
    private static float shakeX = 0, shakeY = 0;
    private static float shakeIntensity = 0;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay) return;
            String text = message.getString();
            handleChat(text);
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (current != null) {
                current.tick();
                if (current.isFinished()) {
                    current = null;
                    particles.clear();
                    shakeIntensity = 0;
                }
            }
            // Update particles
            particles.removeIf(p -> {
                p.tick();
                return p.life <= 0;
            });
            // Decay shake
            shakeIntensity *= 0.92f;
            if (shakeIntensity < 0.1f) shakeIntensity = 0;
            shakeX = (random.nextFloat() - 0.5f) * shakeIntensity;
            shakeY = (random.nextFloat() - 0.5f) * shakeIntensity;
        });

        HudRenderCallback.EVENT.register((context, tickCounter) -> {
            if (current != null) {
                current.render(context, tickCounter);
            }
            // Render free particles on top
            for (Particle p : particles) {
                p.render(context);
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("payhype")
                    .then(ClientCommandManager.argument("amount", StringArgumentType.greedyString())
                            .executes(ctx -> {
                                String arg = StringArgumentType.getString(ctx, "amount").toLowerCase(Locale.ROOT);
                                if (arg.equals("stop") || arg.equals("cancel")) {
                                    current = null;
                                    particles.clear();
                                    shakeIntensity = 0;
                                    ctx.getSource().sendFeedback(Text.literal("§aPayHype animation stopped."));
                                    return 1;
                                }
                                long amount = parseAmount(arg);
                                if (amount >= 10000) {
                                    String name = MinecraftClient.getInstance().getSession().getUsername();
                                    startAnimation(name, amount);
                                    ctx.getSource().sendFeedback(Text.literal("§aTriggered PayHype for §e$" + formatAmount(amount)));
                                } else {
                                    ctx.getSource().sendFeedback(Text.literal("§cAmount too low (min 10k for popup, 100k for full)."));
                                }
                                return 1;
                            }))
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Text.literal("§e/payhype <amount>  e.g. 100k, 1.5b, 10b or stop"));
                        return 1;
                    }));
        });
    }

    private void handleChat(String text) {
        // Ignore if looks like self-typed fake
        if (text.startsWith("<") || text.contains(">") && !text.contains("paid you")) return;

        Matcher m = PAY_PATTERN.matcher(text);
        if (m.find()) {
            String name = m.group(1);
            String numStr = m.group(2).replace(",", "").replace(" ", "");
            String suffix = m.group(3) != null ? m.group(3).toUpperCase() : "";
            try {
                double base = Double.parseDouble(numStr);
                long amount = (long) (base * switch (suffix) {
                    case "K" -> 1_000L;
                    case "M" -> 1_000_000L;
                    case "B" -> 1_000_000_000L;
                    case "T" -> 1_000_000_000_000L;
                    default -> 1L;
                });
                if (amount >= 10_000L) {
                    startAnimation(name, amount);
                }
            } catch (NumberFormatException ignored) {}
        }
    }

    private static long parseAmount(String s) {
        s = s.trim().toLowerCase(Locale.ROOT).replace("$", "").replace(",", "").replace(" ", "");
        double mult = 1;
        if (s.endsWith("k")) { mult = 1_000; s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("m")) { mult = 1_000_000; s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("b")) { mult = 1_000_000_000; s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("t")) { mult = 1_000_000_000_000L; s = s.substring(0, s.length() - 1); }
        try {
            return (long) (Double.parseDouble(s) * mult);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String formatAmount(long amount) {
        if (amount >= 1_000_000_000_000L) return String.format("%.1fT", amount / 1e12);
        if (amount >= 1_000_000_000L) return String.format("%.1fB", amount / 1e9);
        if (amount >= 1_000_000L) return String.format("%.1fM", amount / 1e6);
        if (amount >= 1_000L) return String.format("%.1fK", amount / 1e3);
        return String.valueOf(amount);
    }

    private static void startAnimation(String name, long amount) {
        if (current != null && !current.isFinished()) {
            // Allow stacking or replace? Replace for single focus
            current = null;
            particles.clear();
        }
        current = new Animation(name, amount);
        // Initial impact sound
        playSound(SoundEvents.ENTITY_GENERIC_EXPLODE, 0.8f, 0.7f);
        playSound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
    }

    private static void playSound(SoundEvent sound, float volume, float pitch) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null && client.world != null) {
            client.getSoundManager().play(PositionedSoundInstance.master(sound, pitch, volume));
        }
    }

    private static void addShake(float intensity) {
        shakeIntensity = Math.max(shakeIntensity, intensity);
    }

    // ========== ANIMATION CLASS ==========
    static class Animation {
        final String name;
        final long amount;
        final Tier tier;
        int age = 0;
        final int duration; // ticks, longer for bigger
        boolean finished = false;

        // Phase timings (single continuous animation)
        final int introEnd;      // fullscreen head + name + amount countup
        final int mainStart;
        final int climaxStart;
        final int outroStart;

        Animation(String name, long amount) {
            this.name = name;
            this.amount = amount;
            this.tier = Tier.fromAmount(amount);
            // Longer single animation: 8-25 seconds depending on tier
            this.duration = 160 + tier.ordinal() * 25; // ~8s base + more
            this.introEnd = 60; // 3s intro
            this.mainStart = introEnd;
            this.climaxStart = duration - 80;
            this.outroStart = duration - 40;
        }

        boolean isFinished() { return finished || age >= duration; }

        void tick() {
            age++;
            if (age >= duration) {
                finished = true;
                return;
            }

            MinecraftClient client = MinecraftClient.getInstance();
            if (client.world == null || client.player == null) return;

            float t = age / (float) duration;
            // Continuous particle emission based on phase
            if (age < introEnd) {
                // Soft rising particles
                if (age % 3 == 0) spawnGoldParticles(8);
            } else if (age < climaxStart) {
                // Main show particles
                spawnMainEffects();
            } else {
                // Climax explosion + rain
                spawnClimaxEffects();
            }

            // Periodic sounds
            if (age == 5) playSound(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 0.6f, 1.2f);
            if (age == introEnd) {
                playSound(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 0.9f);
                playSound(SoundEvents.ENTITY_PLAYER_LEVELUP, 0.8f, 1.0f);
                addShake(4f);
            }
            if (age == climaxStart) {
                playSound(SoundEvents.ENTITY_GENERIC_EXPLODE, 1.2f, 0.6f);
                playSound(SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, 0.7f, 1.0f);
                addShake(12f);
            }
            if (age == outroStart) {
                playSound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 0.8f);
            }
        }

        private void spawnGoldParticles(int count) {
            MinecraftClient c = MinecraftClient.getInstance();
            if (c.player == null) return;
            for (int i = 0; i < count; i++) {
                particles.add(new Particle(
                        c.getWindow().getScaledWidth() * 0.5f + (random.nextFloat() - 0.5f) * 200,
                        c.getWindow().getScaledHeight() + 20,
                        (random.nextFloat() - 0.5f) * 4,
                        -3 - random.nextFloat() * 4,
                        0xFFD700, 40 + random.nextInt(30), 4 + random.nextFloat() * 4
                ));
            }
        }

        private void spawnMainEffects() {
            // Rocket trail every few ticks for high tiers
            if (tier.ordinal() >= Tier.MEGA.ordinal() && age % 4 == 0) {
                MinecraftClient c = MinecraftClient.getInstance();
                float cx = c.getWindow().getScaledWidth() * 0.5f;
                float progress = (age - mainStart) / (float) (climaxStart - mainStart);
                float y = c.getWindow().getScaledHeight() - progress * (c.getWindow().getScaledHeight() + 100);
                particles.add(new Particle(cx + (random.nextFloat()-0.5f)*20, y, 0, -1, 0xFFAA00, 15, 6));
                // Smoke
                particles.add(new Particle(cx + (random.nextFloat()-0.5f)*30, y + 10, (random.nextFloat()-0.5f)*2, 0.5f, 0x888888, 25, 8));
            }
            if (age % 5 == 0) spawnGoldParticles(12);
            // Lightning sparks for high
            if (tier.ordinal() >= Tier.INSANE.ordinal() && age % 8 == 0) {
                addShake(2f);
            }
        }

        private void spawnClimaxEffects() {
            // Improved rocket explosion: multi-layer
            if (age == climaxStart + 2) {
                // Core flash particles
                MinecraftClient c = MinecraftClient.getInstance();
                float cx = c.getWindow().getScaledWidth() * 0.5f;
                float cy = c.getWindow().getScaledHeight() * 0.35f;
                for (int i = 0; i < 60; i++) {
                    float angle = (float) (i / 60.0 * Math.PI * 2);
                    float speed = 3 + random.nextFloat() * 8;
                    particles.add(new Particle(cx, cy,
                            (float) Math.cos(angle) * speed,
                            (float) Math.sin(angle) * speed,
                            0xFFFFFF, 20 + random.nextInt(15), 3 + random.nextFloat() * 5));
                }
                // Gold ring
                for (int i = 0; i < 40; i++) {
                    float angle = (float) (i / 40.0 * Math.PI * 2);
                    float speed = 6 + random.nextFloat() * 4;
                    particles.add(new Particle(cx, cy,
                            (float) Math.cos(angle) * speed,
                            (float) Math.sin(angle) * speed,
                            0xFFD700, 30, 5));
                }
                // Secondary orange sparks
                for (int i = 0; i < 30; i++) {
                    float angle = random.nextFloat() * (float) Math.PI * 2;
                    float speed = 2 + random.nextFloat() * 6;
                    particles.add(new Particle(cx, cy,
                            (float) Math.cos(angle) * speed,
                            (float) Math.sin(angle) * speed - 2,
                            0xFF6600, 25, 4));
                }
            }
            // Continuous confetti rain after explosion
            if (age > climaxStart + 10 && age % 2 == 0) {
                MinecraftClient c = MinecraftClient.getInstance();
                for (int i = 0; i < 8; i++) {
                    particles.add(new Particle(
                            random.nextFloat() * c.getWindow().getScaledWidth(),
                            -10,
                            (random.nextFloat() - 0.5f) * 3,
                            2 + random.nextFloat() * 3,
                            random.nextBoolean() ? 0xFFD700 : 0xFF4444,
                            40 + random.nextInt(20), 3 + random.nextFloat() * 3
                    ));
                }
            }
            if (age % 3 == 0) addShake(1.5f);
        }

        void render(DrawContext context, RenderTickCounter tickCounter) {
            MinecraftClient client = MinecraftClient.getInstance();
            int w = client.getWindow().getScaledWidth();
            int h = client.getWindow().getScaledHeight();
            float partial = tickCounter.getTickDelta(false);
            float animT = (age + partial) / (float) duration;

            // Apply shake
            context.getMatrices().push();
            context.getMatrices().translate(shakeX, shakeY, 0);

            // === INTRO: Fullscreen dark overlay + giant head + name + amount ===
            if (age < introEnd + 20) {
                float introProgress = MathHelper.clamp((age + partial) / introEnd, 0, 1);
                float fade = age < introEnd ? easeOutCubic(introProgress) : easeInCubic(1 - (age - introEnd + partial) / 20f);

                // Dark overlay covering whole screen
                int alpha = (int) (220 * fade);
                context.fill(0, 0, w, h, (alpha << 24) | 0x000000);

                // Giant player head in center
                float headScale = 4.0f + 2.0f * easeOutBack(introProgress);
                int headSize = (int) (64 * headScale);
                int hx = w / 2 - headSize / 2;
                int hy = h / 2 - headSize / 2 - 40;

                // Soft glow behind head
                for (int g = 3; g >= 0; g--) {
                    int glowA = (int) (40 * fade / (g + 1));
                    context.fill(hx - g * 8, hy - g * 8, hx + headSize + g * 8, hy + headSize + g * 8,
                            (glowA << 24) | 0xFFD700);
                }

                // Draw player head (skin)
                drawPlayerHead(context, name, hx, hy, headSize);

                // Name
                String displayName = name;
                float nameScale = 2.5f;
                context.getMatrices().push();
                context.getMatrices().translate(w / 2f, hy + headSize + 30, 0);
                context.getMatrices().scale(nameScale, nameScale, 1);
                int nameW = client.textRenderer.getWidth(displayName);
                context.drawTextWithShadow(client.textRenderer, displayName, -nameW / 2, 0, 0xFFFFFF);
                context.getMatrices().pop();

                // Amount counting up
                long displayAmount = (long) (amount * easeOutCubic(Math.min(1, introProgress * 1.5f)));
                String amtStr = "$" + formatAmount(displayAmount);
                float amtScale = 3.0f;
                context.getMatrices().push();
                context.getMatrices().translate(w / 2f, hy + headSize + 70, 0);
                context.getMatrices().scale(amtScale, amtScale, 1);
                int amtW = client.textRenderer.getWidth(amtStr);
                // Gold gradient feel via multiple draws
                context.drawTextWithShadow(client.textRenderer, amtStr, -amtW / 2, 0, 0xFFD700);
                context.getMatrices().pop();

                // Rank title
                String rank = tier.title;
                context.getMatrices().push();
                context.getMatrices().translate(w / 2f, hy + headSize + 110, 0);
                context.getMatrices().scale(1.8f, 1.8f, 1);
                int rankW = client.textRenderer.getWidth(rank);
                context.drawTextWithShadow(client.textRenderer, rank, -rankW / 2, 0, tier.color);
                context.getMatrices().pop();
            }

            // === MAIN PHASE: Scene elements based on tier (single continuous) ===
            if (age >= mainStart && age < duration) {
                float mainT = (age + partial - mainStart) / (float) (duration - mainStart);

                // Soft vignette / dark edges remaining
                int edgeA = (int) (100 * (1 - mainT * 0.5f));
                context.fill(0, 0, w, 40, (edgeA << 24));
                context.fill(0, h - 40, w, h, (edgeA << 24));

                // Top bar with name + amount always visible after intro
                if (age > introEnd) {
                    float topFade = MathHelper.clamp((age - introEnd + partial) / 15f, 0, 1);
                    int barY = 8;
                    // Background bar
                    context.fill(w / 2 - 180, barY, w / 2 + 180, barY + 36, ((int)(180 * topFade) << 24) | 0x111111);
                    // Head small
                    drawPlayerHead(context, name, w / 2 - 170, barY + 2, 32);
                    // Name + amount
                    context.drawTextWithShadow(client.textRenderer, name + "  §6$" + formatAmount(amount),
                            w / 2 - 130, barY + 12, 0xFFFFFF);
                    // Rank badge
                    context.drawTextWithShadow(client.textRenderer, tier.title, w / 2 + 80, barY + 12, tier.color);
                }

                // Rocket for MEGA+
                if (tier.ordinal() >= Tier.MEGA.ordinal()) {
                    renderRocket(context, w, h, mainT);
                }

                // Robots for INSANE+
                if (tier.ordinal() >= Tier.INSANE.ordinal()) {
                    renderRobots(context, w, h, mainT);
                }

                // Golden hands for LEGENDARY+
                if (tier.ordinal() >= Tier.LEGENDARY.ordinal()) {
                    renderGoldenHands(context, w, h, mainT);
                }

                // Dragon for GODLY+
                if (tier.ordinal() >= Tier.GODLY.ordinal()) {
                    renderDragon(context, w, h, mainT);
                }

                // Meteor / Crown / UFO for higher
                if (tier.ordinal() >= Tier.TITAN.ordinal()) {
                    renderTitanEffects(context, w, h, mainT);
                }

                // Continuous coin rain visual
                renderCoinRain(context, w, h, mainT);
            }

            // Flash on climax
            if (age >= climaxStart && age < climaxStart + 8) {
                float flash = 1f - (age + partial - climaxStart) / 8f;
                int fa = (int) (200 * flash);
                context.fill(0, 0, w, h, (fa << 24) | 0xFFFFFF);
            }

            context.getMatrices().pop();
        }

        private void renderRocket(DrawContext ctx, int w, int h, float t) {
            // Rocket flies up then explodes at climax
            float rocketT = MathHelper.clamp(t * 1.4f, 0, 1);
            float x = w * 0.5f;
            float y = h - rocketT * (h * 0.7f);

            // Body
            ctx.fill((int)x - 6, (int)y - 20, (int)x + 6, (int)y + 10, 0xFFCCCCCC);
            // Nose
            ctx.fill((int)x - 4, (int)y - 30, (int)x + 4, (int)y - 20, 0xFFFF4444);
            // Fins
            ctx.fill((int)x - 12, (int)y + 5, (int)x - 6, (int)y + 15, 0xFF888888);
            ctx.fill((int)x + 6, (int)y + 5, (int)x + 12, (int)y + 15, 0xFF888888);
            // Flame
            if (rocketT < 0.95f) {
                int flameH = 15 + (int)(Math.sin(age * 0.8) * 5);
                ctx.fill((int)x - 5, (int)y + 10, (int)x + 5, (int)y + 10 + flameH, 0xFFFFAA00);
                ctx.fill((int)x - 3, (int)y + 10, (int)x + 3, (int)y + 10 + flameH / 2, 0xFFFFFF00);
            }
        }

        private void renderRobots(DrawContext ctx, int w, int h, float t) {
            float bob = (float) Math.sin(age * 0.15) * 8;
            // Left robot
            int rx = (int) (w * 0.15f);
            int ry = (int) (h * 0.55f + bob);
            drawRobot(ctx, rx, ry, 1.2f, true);
            // Right robot
            if (tier.ordinal() >= Tier.LEGENDARY.ordinal()) {
                int rx2 = (int) (w * 0.85f);
                drawRobot(ctx, rx2, ry - 10, 1.0f, false);
            }
        }

        private void drawRobot(DrawContext ctx, int x, int y, float scale, boolean left) {
            int s = (int) (40 * scale);
            // Body
            ctx.fill(x - s/2, y - s, x + s/2, y + s/2, 0xFF4A90D9);
            // Head
            ctx.fill(x - s/3, y - s - s/2, x + s/3, y - s, 0xFF6AB0F9);
            // Eyes glow
            ctx.fill(x - s/5, y - s - s/3, x - s/10, y - s - s/5, 0xFF00FFFF);
            ctx.fill(x + s/10, y - s - s/3, x + s/5, y - s - s/5, 0xFF00FFFF);
            // Arms
            int armSwing = (int) (Math.sin(age * 0.2) * 10);
            ctx.fill(x - s, y - s/2 + armSwing, x - s/2, y, 0xFF3A70B9);
            ctx.fill(x + s/2, y - s/2 - armSwing, x + s, y, 0xFF3A70B9);
            // Legs
            ctx.fill(x - s/3, y + s/2, x - s/8, y + s, 0xFF2A5099);
            ctx.fill(x + s/8, y + s/2, x + s/3, y + s, 0xFF2A5099);
        }

        private void renderGoldenHands(DrawContext ctx, int w, int h, float t) {
            float rise = easeOutCubic(MathHelper.clamp(t * 2, 0, 1));
            int hy = (int) (h - rise * h * 0.4f);
            // Left hand
            drawHand(ctx, (int)(w * 0.2f), hy, true);
            // Right hand
            drawHand(ctx, (int)(w * 0.8f), hy, false);
        }

        private void drawHand(DrawContext ctx, int x, int y, boolean left) {
            // Simplified gold hand shape
            ctx.fill(x - 25, y, x + 25, y + 50, 0xFFFFD700);
            // Fingers
            for (int i = -2; i <= 2; i++) {
                ctx.fill(x + i * 10 - 4, y - 30, x + i * 10 + 4, y, 0xFFFFE066);
            }
            // Shine
            ctx.fill(x - 15, y + 5, x - 5, y + 15, 0xFFFFFFAA);
        }

        private void renderDragon(DrawContext ctx, int w, int h, float t) {
            float fly = (t - 0.3f) * 1.5f;
            if (fly < 0 || fly > 1) return;
            int dx = (int) (-100 + fly * (w + 200));
            int dy = (int) (h * 0.3f + Math.sin(fly * Math.PI * 2) * 40);
            // Body
            ctx.fill(dx, dy, dx + 80, dy + 25, 0xFFFFD700);
            // Head
            ctx.fill(dx + 70, dy - 10, dx + 100, dy + 20, 0xFFFFAA00);
            // Wings
            int wing = (int) (Math.sin(age * 0.3) * 20);
            ctx.fill(dx + 20, dy - 30 - wing, dx + 50, dy, 0xFFFFCC00);
            ctx.fill(dx + 20, dy + 25, dx + 50, dy + 55 + wing, 0xFFFFCC00);
            // Fire breath occasionally
            if (age % 20 < 8) {
                ctx.fill(dx + 100, dy + 5, dx + 140, dy + 15, 0xFFFF4400);
                ctx.fill(dx + 120, dy + 2, dx + 160, dy + 18, 0xFFFFAA00);
            }
        }

        private void renderTitanEffects(DrawContext ctx, int w, int h, float t) {
            // Meteor for TITAN
            if (tier.ordinal() >= Tier.TITAN.ordinal()) {
                float met = MathHelper.clamp((t - 0.4f) * 3, 0, 1);
                if (met > 0 && met < 1) {
                    int mx = (int) (w * 0.7f - met * 100);
                    int my = (int) (-50 + met * (h * 0.6f));
                    ctx.fill(mx - 15, my - 15, mx + 15, my + 15, 0xFFFF6600);
                    ctx.fill(mx - 8, my - 8, mx + 8, my + 8, 0xFFFFFF00);
                    // Trail
                    ctx.fill(mx + 10, my - 40, mx + 25, my, 0x88FF4400);
                }
            }
            // Crown for KING
            if (tier.ordinal() >= Tier.KING.ordinal()) {
                float crownT = MathHelper.clamp((t - 0.5f) * 2, 0, 1);
                int cx = w / 2;
                int cy = (int) (20 + (1 - easeOutBack(crownT)) * 100);
                // Crown shape
                ctx.fill(cx - 30, cy + 10, cx + 30, cy + 25, 0xFFFFD700);
                ctx.fill(cx - 25, cy, cx - 15, cy + 15, 0xFFFFD700);
                ctx.fill(cx - 5, cy - 5, cx + 5, cy + 15, 0xFFFFD700);
                ctx.fill(cx + 15, cy, cx + 25, cy + 15, 0xFFFFD700);
                // Jewels
                ctx.fill(cx - 3, cy + 5, cx + 3, cy + 12, 0xFFFF0000);
            }
        }

        private void renderCoinRain(DrawContext ctx, int w, int h, float t) {
            // Visual only extra coins (particles handle most)
            // Soft gold dust overlay at high tiers
            if (tier.ordinal() >= Tier.MEGA.ordinal()) {
                int dustA = (int) (30 * Math.sin(t * Math.PI));
                // subtle full screen tint
                // (particles already do the heavy lifting)
            }
        }

        private void drawPlayerHead(DrawContext context, String playerName, int x, int y, int size) {
            MinecraftClient client = MinecraftClient.getInstance();
            // Try to get skin from player list
            Identifier skin = null;
            if (client.getNetworkHandler() != null) {
                for (PlayerListEntry entry : client.getNetworkHandler().getPlayerList()) {
                    if (entry.getProfile().getName().equalsIgnoreCase(playerName)) {
                        skin = entry.getSkinTextures().texture();
                        break;
                    }
                }
            }
            if (skin == null) {
                // Fallback: default steve-like or just a gold square with initial
                context.fill(x, y, x + size, y + size, 0xFF555555);
                context.fill(x + 4, y + 4, x + size - 4, y + size - 4, 0xFF888888);
                String init = playerName.isEmpty() ? "?" : playerName.substring(0, 1).toUpperCase();
                context.drawTextWithShadow(client.textRenderer, init, x + size / 2 - 4, y + size / 2 - 4, 0xFFFFFF);
                return;
            }
            // Draw head UV (8x8 face from 64x64 skin)
            // In 1.21 DrawContext has drawTexture
            context.drawTexture(skin, x, y, size, size, 8, 8, 8, 8, 64, 64);
            // Hat layer
            context.drawTexture(skin, x, y, size, size, 40, 8, 8, 8, 64, 64);
        }
    }

    // ========== TIER SYSTEM ==========
    enum Tier {
        POPUP(10_000L, "PAY", 0xAAAAAA),
        BIG(100_000L, "BIG PAY", 0x55FF55),
        MEGA(1_000_000L, "MEGA PAY", 0x55FFFF),
        INSANE(10_000_000L, "INSANE PAY", 0xFF55FF),
        LEGENDARY(100_000_000L, "LEGENDARY", 0xFFAA00),
        GODLY(1_000_000_000L, "GODLY PAY", 0xFF5555),
        TITAN(1_500_000_000L, "TITAN PAY", 0xFFD700),
        KING(2_000_000_000L, "KING PAY", 0xFFFF55),
        GALACTIC(5_000_000_000L, "GALACTIC", 0xAA00FF),
        ULTIMATE(10_000_000_000L, "ULTIMATE", 0xFFFFFF);

        final long min;
        final String title;
        final int color;

        Tier(long min, String title, int color) {
            this.min = min;
            this.title = title;
            this.color = color;
        }

        static Tier fromAmount(long amount) {
            Tier result = POPUP;
            for (Tier t : values()) {
                if (amount >= t.min) result = t;
            }
            return result;
        }
    }

    // ========== SIMPLE PARTICLE ==========
    static class Particle {
        float x, y, vx, vy;
        int color;
        int life, maxLife;
        float size;

        Particle(float x, float y, float vx, float vy, int color, int life, float size) {
            this.x = x; this.y = y; this.vx = vx; this.vy = vy;
            this.color = color; this.life = this.maxLife = life; this.size = size;
        }

        void tick() {
            x += vx;
            y += vy;
            vy += 0.08f; // gravity
            vx *= 0.99f;
            life--;
        }

        void render(DrawContext ctx) {
            float alpha = life / (float) maxLife;
            int a = (int) (255 * alpha);
            int col = (a << 24) | (color & 0x00FFFFFF);
            int s = (int) size;
            ctx.fill((int)x - s/2, (int)y - s/2, (int)x + s/2, (int)y + s/2, col);
        }
    }

    // Easing functions for smooth motion
    static float easeOutCubic(float t) {
        return 1 - (float) Math.pow(1 - t, 3);
    }
    static float easeInCubic(float t) {
        return t * t * t;
    }
    static float easeOutBack(float t) {
        float c1 = 1.70158f;
        float c3 = c1 + 1;
        return 1 + c3 * (float) Math.pow(t - 1, 3) + c1 * (float) Math.pow(t - 1, 2);
    }
}
