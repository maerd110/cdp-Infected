package com.cdp.infected.client;

import com.cdp.codpattern.app.match.model.ModePlayerValue;
import com.cdp.codpattern.app.match.model.ModeRuntimeStateSnapshot;
import com.cdp.codpattern.client.ClientMatchState;
import com.cdp.codpattern.client.ClientModeRuntimeState;
import com.cdp.codpattern.client.gui.minimap.MinimapClient;
import com.cdp.codpattern.client.gui.minimap.MinimapData;
import com.cdp.infected.InfectedMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = InfectedMod.ID, value = Dist.CLIENT)
public final class InfectedMinimap {
    private static final ResourceLocation SOURCE = ResourceLocation.fromNamespaceAndPath(InfectedMod.ID, "match");
    private static MinimapClient.Session lastSession;
    private static ModeRuntimeStateSnapshot lastSnapshot;

    private InfectedMinimap() {}

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        String room = ClientMatchState.roomContextName();
        var session = room != null && room.startsWith(InfectedMod.TYPE + "|") ? MinimapClient.currentSession().orElse(null) : null;
        // A phase change can arrive before the next runtime snapshot.
        var snapshot = session != null && "PLAYING".equals(ClientMatchState.currentPhase())
                ? ClientModeRuntimeState.snapshot(room).orElse(null) : null;
        if (session == lastSession && snapshot == lastSnapshot) return;
        lastSession = session;
        lastSnapshot = snapshot;
        if (session == null) return; // CDP revokes all requests on room or world changes.
        var arena = arena(session.room(), session.dimension().toString(), snapshot);
        if (arena == null) MinimapClient.hide(SOURCE, session);
        else MinimapClient.show(SOURCE, session, arena);
    }

    static MinimapData.Arena arena(String room, String dimension, ModeRuntimeStateSnapshot snapshot) {
        if (snapshot == null || !room.equals(snapshot.roomKey()) || !"PLAYING".equals(snapshot.phaseKey())
                || !ModePlayerValue.ofString(dimension).equals(snapshot.playerValues().get("mapDimension"))) return null;
        try {
            return new MinimapData.Arena(coordinate(snapshot, "minimapMinX"), coordinate(snapshot, "minimapMinZ"),
                    coordinate(snapshot, "minimapMaxX"), coordinate(snapshot, "minimapMaxZ"));
        } catch (IllegalArgumentException missingOrInvalidBounds) {
            return null;
        }
    }

    private static int coordinate(ModeRuntimeStateSnapshot snapshot, String key) {
        var value = snapshot.playerValues().get(key);
        if (value == null || value.type() != ModePlayerValue.Type.INT) throw new IllegalArgumentException(key);
        return Integer.parseInt(value.value());
    }
}
