package com.cdp.infected.client;

import com.cdp.codpattern.app.match.model.ModePlayerValue;
import com.cdp.codpattern.app.match.model.ModeRuntimeStateSnapshot;
import com.cdp.codpattern.client.gui.minimap.MinimapData;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class InfectedMinimapTest {
    private static final String ROOM = "infected|test";
    private static final String DIMENSION = "minecraft:overworld";

    public static void run() {
        var values = new HashMap<String, ModePlayerValue>();
        values.put("mapDimension", ModePlayerValue.ofString(DIMENSION));
        values.put("minimapMinX", ModePlayerValue.ofInt(-11));
        values.put("minimapMinZ", ModePlayerValue.ofInt(-1));
        values.put("minimapMaxX", ModePlayerValue.ofInt(3));
        values.put("minimapMaxZ", ModePlayerValue.ofInt(0));
        var playing = snapshot("PLAYING", values);
        var expected = new MinimapData.Arena(-11, -1, 3, 0);
        if (!expected.equals(InfectedMinimap.arena(ROOM, DIMENSION, playing))) throw new AssertionError("arena bounds");
        hidden("infected|other", DIMENSION, playing);
        hidden(ROOM, "minecraft:the_end", playing);
        hidden(ROOM, DIMENSION, null);
        for (var phase : List.of("WAITING", "START_VOTE", "COUNTDOWN", "ENDED")) {
            hidden(ROOM, DIMENSION, snapshot(phase, values));
        }
        values.put("minimapMaxZ", ModePlayerValue.ofInt(-1));
        hidden(ROOM, DIMENSION, snapshot("PLAYING", values));
        values.put("minimapMaxZ", new ModePlayerValue(ModePlayerValue.Type.INT, "invalid"));
        hidden(ROOM, DIMENSION, snapshot("PLAYING", values));
        values.remove("minimapMaxZ");
        hidden(ROOM, DIMENSION, snapshot("PLAYING", values));
    }

    private static ModeRuntimeStateSnapshot snapshot(String phase, Map<String, ModePlayerValue> values) {
        return new ModeRuntimeStateSnapshot(ROOM, phase, 100, List.of(), values, List.of(), 1);
    }

    private static void hidden(String room, String dimension, ModeRuntimeStateSnapshot snapshot) {
        if (InfectedMinimap.arena(room, dimension, snapshot) != null) throw new AssertionError("unexpected map for " + snapshot);
    }
}
