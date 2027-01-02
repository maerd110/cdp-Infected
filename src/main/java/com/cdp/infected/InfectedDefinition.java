package com.cdp.infected;

import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.codpattern.config.storage.MapStorageRegistration;
import com.cdp.infected.InfectedStorage.MapData;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointKind;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Set;

/** Batch saves only verify native data. Point mutations are owned by the identity-aware V2 writer. */
enum InfectedDefinition implements MapStorageRegistration.DefinitionPolicy {
    INSTANCE;

    static final String SURVIVORS = "survivorSpawns", INFECTED = "infectedSpawns", END = "matchEndTeleportPoint";
    private static final Set<String> POINT = Set.of("Position", "Dimension", "Yaw", "Pitch", "Kind");
    private static final Set<String> ROOT = Set.of("mapName", "gameType", "areaData", "levelName", SURVIVORS, INFECTED, END);

    @Override public boolean requireUnchangedBatchDefinition() { return true; }

    @Override public void accept(JsonObject doc) {
        var data = MapDefinitionCodec.decode(MapData.CODEC, doc);
        var area = doc.getAsJsonObject("areaData");
        for (String key : List.of("Position1", "Position2"))
            if (area.has(key)) BlockPos.CODEC.parse(JsonOps.INSTANCE, area.get(key)).result().orElseThrow();
        for (String field : List.of(SURVIVORS, INFECTED)) {
            for (var entry : doc.getAsJsonArray(field)) {
                var point = decode(entry.getAsJsonObject());
                if (!point.getDimension().location().equals(data.levelName()) || point.getKind() != SpawnPointKind.INITIAL)
                    throw new IllegalArgumentException("Invalid Infected spawn dimension or kind");
            }
        }
        if (doc.has(END)) decode(doc.getAsJsonObject(END));
    }

    private static SpawnPointData decode(JsonObject value) {
        var point = MapDefinitionCodec.decode(SpawnPointData.CODEC, value);
        if (ResourceLocation.tryParse(value.get("Dimension").getAsString()) == null
                || !Float.isFinite(point.getYaw()) || !Float.isFinite(point.getPitch()))
            throw new IllegalArgumentException("Invalid spawn");
        if (value.has("Position")) BlockPos.CODEC.parse(JsonOps.INSTANCE,value.get("Position")).result().orElseThrow();
        if (value.has("Pitch") && (!value.get("Pitch").isJsonPrimitive() || !value.getAsJsonPrimitive("Pitch").isNumber()))
            throw new IllegalArgumentException("Invalid pitch");
        if (value.has("Kind") && !point.getKind().serializedName().equalsIgnoreCase(value.get("Kind").getAsString()))
            throw new IllegalArgumentException("Unknown point kind");
        return point;
    }

    static void copyUnknown(JsonObject previous, JsonObject encoded, Set<String> known) {
        previous.entrySet().forEach(e -> {
            if (!known.contains(e.getKey())) encoded.add(e.getKey(), e.getValue().deepCopy());
        });
    }

    static JsonObject retainPoint(JsonObject old, JsonObject encoded) {
        copyUnknown(old, encoded, POINT);
        return encoded;
    }

    @Override public void preserveExtensions(JsonObject previous, JsonObject encoded) {
        var old = MapDefinitionCodec.decode(MapData.CODEC, previous);
        var next = MapDefinitionCodec.decode(MapData.CODEC, encoded);
        if (!old.levelName().equals(next.levelName())
                || !old.survivorSpawns().equals(next.survivorSpawns())
                || !old.infectedSpawns().equals(next.infectedSpawns()))
            throw new IllegalArgumentException("Stale Infected definition");
        copyUnknown(previous, encoded, ROOT);
        copyUnknown(previous.getAsJsonObject("areaData"), encoded.getAsJsonObject("areaData"),
                Set.of("Position1","Position2"));
        if (previous.has(END) && encoded.has(END))
            retainPoint(previous.getAsJsonObject(END), encoded.getAsJsonObject(END));
        encoded.add(SURVIVORS, previous.getAsJsonArray(SURVIVORS).deepCopy());
        encoded.add(INFECTED, previous.getAsJsonArray(INFECTED).deepCopy());
    }
}
