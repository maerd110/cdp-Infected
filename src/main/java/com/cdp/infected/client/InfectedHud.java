package com.cdp.infected.client;

import com.cdp.codpattern.app.match.model.ModeRuntimeStateSnapshot;
import com.cdp.codpattern.client.ClientMatchState;
import com.cdp.codpattern.client.ClientModeRuntimeState;
import com.cdp.codpattern.client.gui.minimap.MinimapClient;
import com.cdp.codpattern.client.gui.overlay.TdmHudOverlay;
import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import com.cdp.codpattern.fpsmatch.room.PlayerInfo;
import com.cdp.infected.InfectedMod;
import com.cdp.infected.client.mixin.ThrowableHudAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Locale;

@Mod.EventBusSubscriber(modid = InfectedMod.ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class InfectedHud {
    private static ModeRuntimeStateSnapshot lastSnapshot;
    private static long receivedAt;

    private InfectedHud() {}

    @SubscribeEvent
    public static void register(RegisterGuiOverlaysEvent event) {
        event.registerAboveAll("infected", (forge, gui, partial, width, height) -> render(gui, partial, width, height));
    }

    private static void render(GuiGraphics gui, float partial, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        String room = ClientMatchState.roomContextName();
        if (mc.level == null || mc.player == null || mc.getOverlay() != null || mc.options.hideGui
                || room == null || !room.startsWith(InfectedMod.TYPE + "|")) {
            lastSnapshot = null;
            return;
        }
        var snapshot = ClientModeRuntimeState.snapshot(room).orElse(null);
        if (snapshot == null || !switch (snapshot.phaseKey()) {
            case "COUNTDOWN", "PLAYING", "ENDED" -> true;
            default -> false;
        }) return;
        if (snapshot != lastSnapshot) {
            lastSnapshot = snapshot;
            receivedAt = mc.level.getGameTime();
        }
        long elapsed = Math.max(0, mc.level.getGameTime() - receivedAt);
        int timer = Math.max(0, snapshot.remainingTimeTicks() - (int) Math.min(Integer.MAX_VALUE, elapsed));
        int center = width / 2;
        int bar = Math.min(101, Math.max(64, width / 6));
        var minimap = MinimapClient.visibleBounds(height).orElse(null);
        if (minimap != null) center = Math.max(center, minimap.right() + bar + 7);
        int top = 6;
        Font font = mc.font;
        drawTeam(gui, font, snapshot, "infected", InfectedMod.RED, center - bar - 3, bar, top, true);
        drawTeam(gui, font, snapshot, "survivors", InfectedMod.BLUE, center + 3, bar, top, false);
        var roster = ClientMatchState.teamPlayersSnapshot();
        var infected = roster.getOrDefault("infected", List.of());
        int leftSpace = center - bar - 11;
        int leftTop = top;
        if (minimap != null) {
            int beside = leftSpace - minimap.right();
            if (beside >= 15 * Math.min(5, infected.size())) leftSpace = beside;
            else leftTop = minimap.bottom() + 4;
        }
        drawRoster(gui, mc, infected, center - bar - 7, leftTop, leftSpace, true, InfectedMod.RED);
        drawRoster(gui, mc, roster.getOrDefault("survivors", List.of()), center + bar + 7, top, width - center - bar - 11, false, InfectedMod.BLUE);

        String winner = value(snapshot, "winner");
        String phase = snapshot.phaseKey();
        int seconds = (timer + 19) / 20;
        Component centerLine = switch (phase) {
            case "COUNTDOWN" -> Component.translatable("hud.cdp_infected.countdown", seconds);
            case "ENDED" -> Component.translatable("hud.cdp_infected.winner." + winner);
            default -> Component.literal(String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60));
        };
        label(gui, font, centerLine, center, top + 27);
        if (mc.screen != null) return;
        if ("PLAYING".equals(phase) && mc.player.isSpectator()) {
            int respawn = Math.max(0, integer(snapshot, "respawn") - (int) Math.min(Integer.MAX_VALUE, elapsed));
            label(gui, font, respawn == 0 ? Component.translatable("hud.cdp_infected.spawning")
                    : Component.translatable("hud.cdp_infected.respawn", (respawn + 19) / 20), width / 2, height / 2 + 22);
        } else if (!mc.player.isSpectator() && !"ENDED".equals(phase)) {
            String side = value(snapshot, "team");
            var gameplay = TdmHudOverlay.INSTANCE;
            gameplay.renderSharedPlayerScreenEffects(gui, partial, width, height);
            gameplay.renderSharedPlayerStatusHud(gui, font, width, height,
                    Component.translatable("team.cdp_infected." + side).getString(),
                    "infected".equals(side) ? InfectedMod.RED : InfectedMod.BLUE);
            if ("survivors".equals(side)
                    || !ThrowableInventoryService.getDisplayStack(mc.player, ThrowableInventoryService.SLOT_ONE).isEmpty()
                    || !ThrowableInventoryService.getDisplayStack(mc.player, ThrowableInventoryService.SLOT_TWO).isEmpty()) {
                ((ThrowableHudAccessor) gameplay).cdpInfected$renderThrowableSlots(gui, font, width, height);
            }
        }
    }

    private static void drawTeam(GuiGraphics gui, Font font, ModeRuntimeStateSnapshot state, String team,
                                 int accent, int x, int w, int y, boolean left) {
        gui.drawManaged(() -> {
            for (int i = 0; i < w; i++) {
                float amount = (left ? i : w - i - 1) / (float) (w - 1);
                int alpha = Math.round(20 + 235 * amount * amount);
                gui.fill(x + i, y, x + i + 1, y + 24, alpha << 24 | accent & 0xFFFFFF);
                gui.fill(x + i, y + 24, x + i + 1, y + 25, alpha << 24 | 0xFFFFFF);
            }
        });
        String count = Integer.toString(integer(state, team + "Score"));
        int countW = font.width(count);
        gui.drawString(font, count, left ? x + w - countW - 7 : x + 7, y + 8, 0xFFFFFFFF);
        String name = Component.translatable("team.cdp_infected." + team).getString();
        name = font.plainSubstrByWidth(name, Math.max(0, w - countW - 19));
        gui.drawString(font, name, left ? x + 6 : x + w - 6 - font.width(name), y + 8, 0xFFFFFFFF);
    }

    private static void drawRoster(GuiGraphics gui, Minecraft mc, List<PlayerInfo> roster, int edge, int y,
                                   int space, boolean left, int accent) {
        if (space < 14 || roster.isEmpty()) return;
        int size = Math.min(22, Math.max(12, space / Math.min(5, roster.size()) - 3));
        int perRow = Math.max(1, space / (size + 3));
        for (int i = 0; i < roster.size(); i++) {
            PlayerInfo member = roster.get(i);
            int offset = (i % perRow) * (size + 3);
            int x = left ? edge - size - offset : edge + offset;
            int top = y + (i / perRow) * (size + 11);
            var networkPlayer = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(member.uuid());
            var skin = networkPlayer == null ? DefaultPlayerSkin.getDefaultSkin(member.uuid()) : networkPlayer.getSkinLocation();
            gui.fill(x - 1, top - 1, x + size + 1, top + size + 9, 0xD51A2228);
            PlayerFaceRenderer.draw(gui, skin, x, top, size);
            if (!member.isAlive()) gui.fill(x, top, x + size, top + size, 0xB3000000);
            gui.fill(x, top + size, x + size, top + size + 1, accent);
            String kd = member.kills() + "/" + member.deaths();
            float scale = Math.min(.78f, (size - 1f) / Math.max(1, mc.font.width(kd)));
            gui.pose().pushPose();
            gui.pose().translate(x + size / 2f, top + size + 2f, 0);
            gui.pose().scale(scale, scale, 1);
            gui.drawCenteredString(mc.font, kd, 0, 0, 0xFFFFFFFF);
            gui.pose().popPose();
        }
    }

    private static void label(GuiGraphics gui, Font font, Component text, int center, int y) {
        int half = (font.width(text) + 12) / 2;
        gui.fill(center - half, y, center + half + 1, y + 13, 0xCF131A24);
        gui.drawCenteredString(font, text, center, y + 2, 0xFFFFFFFF);
    }

    private static String value(ModeRuntimeStateSnapshot state, String key) {
        var value = state.playerValues().get(key);
        return value == null ? "" : value.value();
    }

    private static int integer(ModeRuntimeStateSnapshot state, String key) {
        String value = value(state, key);
        return value.isEmpty() ? 0 : Integer.parseInt(value);
    }
}
