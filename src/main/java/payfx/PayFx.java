package payfx;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.*;
import java.util.regex.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;

public class PayFx implements ClientModInitializer {
    // Whole-line match, so someone typing "X paid you $1B" in chat doesn't trigger it.
    private static final Pattern PAID = Pattern.compile(
        "^\\s*(\\.?\\w{2,17}) paid you \\$ ?([\\d,]+(?:\\.\\d+)?)\\s?([KMBTkmbt]?)\\.?\\s*$");

    private record Pay(String name, double amount) {}
    private final Deque<Pay> queue = new ArrayDeque<>();
    private Pay current;
    private long start;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay) return;
            Matcher m = PAID.matcher(message.getString().replaceAll("§.", ""));
            if (m.matches()) queue.add(new Pay(m.group(1), parse(m.group(2), m.group(3))));
        });

        // /payfx 25M  -> test any amount without real money
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommands.literal("payfx").then(
                ClientCommands.argument("amount", StringArgumentType.word()).executes(c -> {
                    Matcher m = Pattern.compile("([\\d.]+)([KMBTkmbt]?)")
                        .matcher(StringArgumentType.getString(c, "amount"));
                    if (!m.matches()) return 0;
                    try { queue.add(new Pay("TestPlayer", parse(m.group(1), m.group(2)))); }
                    catch (NumberFormatException e) { return 0; }
                    return 1;
                }))));

        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("payfx", "effects"), this::draw);
    }

    private static double parse(String number, String suffix) {
        double v = Double.parseDouble(number.replace(",", ""));
        return v * switch (suffix.toUpperCase(Locale.ROOT)) {
            case "K" -> 1e3; case "M" -> 1e6; case "B" -> 1e9; case "T" -> 1e12; default -> 1;
        };
    }

    private static int tier(double a) {
        return a >= 1e9 ? 5 : a >= 1e8 ? 4 : a >= 1e7 ? 3 : a >= 1e6 ? 2 : a >= 1e5 ? 1 : 0;
    }

    private static String money(double a) {
        String[] s = {"", "K", "M", "B", "T"};
        int i = 0;
        while (a >= 1000 && i < 4) { a /= 1000; i++; }
        return "$" + new java.text.DecimalFormat("0.##").format(a) + s[i];
    }

    private static void play(SoundEvent sound, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, 1f));
    }

    private void draw(GuiGraphicsExtractor g, DeltaTracker delta) {
        long now = System.nanoTime();
        if (current != null && (now - start) / 1e9 > 3 + tier(current.amount())) current = null;
        if (current == null) {
            current = queue.poll();
            if (current == null) return;
            start = now;
            int t = tier(current.amount());
            play(SoundEvents.PLAYER_LEVELUP, 1.4f - t * 0.1f);
            if (t >= 2) play(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 1f);
            if (t >= 3) play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f);
            if (t >= 5) play(SoundEvents.ENDER_DRAGON_GROWL, 1f);
        }

        int t = tier(current.amount());
        float time = (float) ((now - start) / 1e9);
        float fade = Math.max(0, Math.min(1, 3 + t - time));
        int w = g.guiWidth(), h = g.guiHeight(), cx = w / 2, cy = h / 3;
        int[] colors = {0x55FF55, 0x55FFFF, 0x5599FF, 0xCC55FF, 0xFFAA00, 0xFFD700};
        boolean rainbow = t >= 4;
        int main = rainbow ? hue(time * 0.5f) : colors[t];

        // Screen flash (tier 2+)
        if (t >= 2 && time < 0.6f) g.fill(0, 0, w, h, argb((0.6f - time) * 0.6f, main));

        // Rotating light rays (tier 3+)
        if (t >= 3) {
            for (int i = 0; i < 6 + t * 2; i++) {
                g.pose().pushMatrix();
                g.pose().translate(cx, cy);
                g.pose().rotate((float) (i * Math.PI * 2 / (6 + t * 2)) + time * 0.6f);
                g.fill(20, -3, w, 3, argb(0.18f * fade, rainbow ? hue(i / 12f + time) : main));
                g.pose().popMatrix();
            }
        }

        // Particle bursts: more of them, more often, with bigger payments
        for (int b = 0; b <= t; b++) {
            float age = time - b * 0.35f;
            if (age < 0) continue;
            age %= 2f;
            Random r = new Random(b * 97L);
            int bx = b == 0 ? cx : r.nextInt(w), by = b == 0 ? cy : r.nextInt(h / 2 + 1);
            for (int i = 0; i < 30 + t * 20; i++) {
                double angle = r.nextDouble() * Math.PI * 2, speed = 30 + r.nextDouble() * (60 + t * 25);
                int x = bx + (int) (Math.cos(angle) * speed * age);
                int y = by + (int) (Math.sin(angle) * speed * age + 40 * age * age);
                int color = rainbow ? hue(r.nextFloat()) : main;
                g.fill(x, y, x + 3, y + 3, argb((1 - age / 2) * fade, color));
            }
        }

        // Money rain (tier 4+)
        Font font = Minecraft.getInstance().font;
        if (t >= 4) {
            Random r = new Random(5);
            for (int i = 0; i < (t == 5 ? 90 : 40); i++) {
                int x = r.nextInt(w);
                int y = (int) ((r.nextInt(h) + time * (60 + r.nextInt(90))) % h);
                g.text(font, "$", x, y, argb(fade, 0x55FF55));
            }
        }

        // Name and amount, popping in and shaking for huge payments
        float pop = Math.min(1, time * 4);
        float shake = t >= 3 && time < 1.5f ? (float) Math.sin(time * 80) * t : 0;
        label(g, font, current.name(), cx + shake, cy - 20, (2 + t * 0.5f) * pop, argb(fade, main));
        label(g, font, "paid you " + money(current.amount()), cx - shake, cy + 20,
            (1.2f + t * 0.25f) * pop, argb(fade, 0xFFFFFF));
        if (t == 5) label(g, font, "LEGENDARY!", cx, cy - 55, 2 + (float) Math.sin(time * 8) * 0.3f,
            argb(fade, hue(time)));
    }

    private static void label(GuiGraphicsExtractor g, Font font, String s, float x, float y, float scale, int color) {
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(scale, scale);
        g.centeredText(font, s, 0, -4, color);
        g.pose().popMatrix();
    }

    private static int argb(float alpha, int rgb) {
        return ((int) (Math.max(0, Math.min(1, alpha)) * 255) << 24) | (rgb & 0xFFFFFF);
    }

    private static int hue(float h) {
        return java.awt.Color.HSBtoRGB(h, 0.8f, 1f) & 0xFFFFFF;
    }
}
