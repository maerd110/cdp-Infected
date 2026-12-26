package com.cdp.infected;

import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.codpattern.config.storage.MapStorageRegistration;
import com.cdp.infected.InfectedStorage.MapData;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointKind;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Set;

/** Preserve opaque fields during ordinary saves as well as edits. Only the original tool performs
 * positional array surgery outside the host's identity-aware batch writer. */
enum InfectedDefinition implements MapStorageRegistration.DefinitionPolicy {
    INSTANCE;

    static final String SURVIVORS = "survivorSpawns", INFECTED = "infectedSpawns", END = "matchEndTeleportPoint";
    private static final Set<String> POINT = Set.of("Position", "Dimension", "Yaw", "Pitch", "Kind");
    private static final Set<String> ROOT = Set.of("mapName", "gameType", "areaData", "levelName", SURVIVORS, INFECTED, END);
    private record Mutation(MapData before, String field, int removed) {}
    private static final ThreadLocal<Mutation> LEGACY = new ThreadLocal<>();

    public boolean requireUnchangedBatchDefinition() { return true; }

    static void originalEdit(MapData before, String field, int removed, Runnable write) {
        if (LEGACY.get() != null) throw new IllegalStateException("Nested legacy edit");
        LEGACY.set(new Mutation(before,field,removed));
        try { write.run(); }
        finally { LEGACY.remove(); }
    }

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
        var mutation = LEGACY.get();
        var old = MapDefinitionCodec.decode(MapData.CODEC, previous);
        var next = MapDefinitionCodec.decode(MapData.CODEC, encoded);
        if (!old.levelName().equals(next.levelName()) || mutation != null && !old.equals(mutation.before()))
            throw new IllegalArgumentException("Stale Infected definition");
        copyUnknown(previous, encoded, ROOT);
        copyUnknown(previous.getAsJsonObject("areaData"), encoded.getAsJsonObject("areaData"),
                Set.of("Position1","Position2"));
        if (previous.has(END) && encoded.has(END))
            retainPoint(previous.getAsJsonObject(END), encoded.getAsJsonObject(END));
        retainArray(previous, encoded, SURVIVORS, mutation);
        retainArray(previous, encoded, INFECTED, mutation);
    }

    private static void retainArray(JsonObject previous, JsonObject encoded, String key, Mutation mutation) {
        JsonArray source = previous.getAsJsonArray(key), target = encoded.getAsJsonArray(key);
        boolean editing = mutation != null && key.equals(mutation.field());
        int removed = editing ? mutation.removed() : -1;
        int change = target.size() - source.size();
        if (removed >= source.size() || (removed >= 0 ? change != -1 : change != 0 && (!editing || change != 1)))
            throw new IllegalArgumentException("Ambiguous spawn edit");
        for (int n = 0; n < target.size(); n++) {
            int from = removed >= 0 && n >= removed ? n + 1 : n;
            if (from == source.size()) continue; // Only an explicitly appended legacy spawn can be new.
            var a = source.get(from).getAsJsonObject();
            var b = target.get(n).getAsJsonObject();
            var before = decode(a);
            var after = decode(b);
            if (!before.equals(after) && !(editing && change == 0 && before.getPosition().equals(after.getPosition())))
                throw new IllegalArgumentException("Unproven spawn identity");
            retainPoint(a,b);
        }
    }
}
