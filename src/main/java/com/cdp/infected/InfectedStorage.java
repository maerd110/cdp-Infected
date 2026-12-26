package com.cdp.infected;

import com.cdp.codpattern.app.match.persistence.CommonModeMapData;
import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.codpattern.app.match.persistence.ModeMapMutationProvider;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.compat.fpsmatch.map.FpsMatchMapRegistry;
import com.cdp.codpattern.config.storage.MapStorageRegistration;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.data.save.FPSMDataManager;
import com.phasetranscrystal.fpsmatch.core.data.save.SaveHolder;
import com.phasetranscrystal.fpsmatch.core.event.RegisterFPSMSaveDataEvent;
import com.phasetranscrystal.fpsmatch.core.map.BaseMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Optional;

import static com.cdp.infected.InfectedMod.TYPE;
import static com.cdp.infected.InfectedRules.Side.INFECTED;
import static com.cdp.infected.InfectedRules.Side.SURVIVORS;

@Mod.EventBusSubscriber(modid = InfectedMod.ID)
public final class InfectedStorage implements ModeMapMutationProvider {
    static final InfectedStorage INSTANCE = new InfectedStorage();
    private InfectedStorage() {}

    public record MapData(String gameType, String mapName, ResourceLocation levelName, AreaData areaData,
                          List<SpawnPointData> survivorSpawns, List<SpawnPointData> infectedSpawns,
                          Optional<SpawnPointData> matchEndTeleportPoint) {
        static final Codec<MapData> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("gameType").forGetter(MapData::gameType),
                Codec.STRING.fieldOf("mapName").forGetter(MapData::mapName),
                ResourceLocation.CODEC.fieldOf("levelName").forGetter(MapData::levelName),
                AreaData.CODEC.fieldOf("areaData").forGetter(MapData::areaData),
                SpawnPointData.CODEC.listOf().fieldOf("survivorSpawns").forGetter(MapData::survivorSpawns),
                SpawnPointData.CODEC.listOf().fieldOf("infectedSpawns").forGetter(MapData::infectedSpawns),
                SpawnPointData.CODEC.optionalFieldOf("matchEndTeleportPoint").forGetter(MapData::matchEndTeleportPoint)
        ).apply(i, MapData::new));

        public MapData {
            if (!TYPE.equals(gameType)) throw new IllegalArgumentException("Expected an Infected map.");
            survivorSpawns = List.copyOf(survivorSpawns);
            infectedSpawns = List.copyOf(infectedSpawns);
        }
    }

    @SubscribeEvent
    public static void register(RegisterFPSMSaveDataEvent event) {
        var holder = new SaveHolder.Builder<>(MapData.CODEC)
                .withReadHandler(INSTANCE::load)
                .withWriteHandler(manager -> FpsMatchMapRegistry.listMaps(TYPE).forEach(map ->
                        manager.saveMapInBatch(TYPE, map.getMapName(), () -> {
                            if (InfectedMod.EXTENDED) INSTANCE.save(map, manager);
                            else {
                                var snapshot = INSTANCE.capturePayload(map);
                                InfectedDefinition.originalEdit(snapshot, "", -1,
                                        () -> manager.saveData(snapshot, map.getMapName(), true));
                            }
                        })))
                .build();
        event.registerMapData(MapData.class,
                new MapStorageRegistration(TYPE, InfectedMod.ID, TYPE, List.of(), InfectedDefinition.INSTANCE, null), holder);
    }

    private void load(MapData data) {
        if (FpsMatchMapRegistry.findByName(TYPE, data.mapName()).isPresent()) return;
        var server = FPSMCore.getInstance().getServer();
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, data.levelName()));
        if (level == null) throw new IllegalStateException("Missing dimension " + data.levelName());
        var map = create(level, data.mapName(), data.areaData(), data);
        try {
            FpsMatchMapRegistry.register(TYPE, map);
        } catch (RuntimeException failure) {
            retire(map);
            throw failure;
        }
    }

    private InfectedMap create(ServerLevel level, String name, AreaData area, MapData data) {
        if (!level.dimension().location().equals(data.levelName())) throw new IllegalArgumentException("Wrong map dimension");
        var map = new InfectedMap(level, name, area);
        applyPayload(map, data);
        return map;
    }

    @Override public String gameType() { return TYPE; }

    @Override public MapData capturePayload(BaseMap base) {
        var map = (InfectedMap) base;
        return new MapData(TYPE, map.getMapName(), map.getServerLevel().dimension().location(), map.getMapArea(),
                map.team(SURVIVORS).getSpawnPointsData(), map.team(INFECTED).getSpawnPointsData(),
                map.matchEndTeleportPoint());
    }

    @Override public void applyPayload(BaseMap base, Object payload) {
        var map = (InfectedMap) base;
        var data = (MapData) payload;
        if (!map.mapArea.equals(data.areaData())) throw new IllegalArgumentException("Resize requires replacement");
        map.team(SURVIVORS).setAllSpawnPointData(data.survivorSpawns());
        map.team(INFECTED).setAllSpawnPointData(data.infectedSpawns());
        map.team(SURVIVORS).clearPlayerSpawnPointAssignments();
        map.team(INFECTED).clearPlayerSpawnPointAssignments();
        map.setMatchEndTeleportPoint(data.matchEndTeleportPoint().orElse(null));
    }

    static boolean editable(InfectedMap map) {
        var server = map.getServerLevel().getServer();
        return map.isWaitingPhase() && !map.recoveryBlocked() && !map.getMapTeams().hasMembers()
                && !map.termination().hasLease(map.roomId())
                && MapManagementService.editBlockedReason(server, map.roomId(), "idle",
                        map.termination().progress(map.roomId()).offlinePending() > 0).isEmpty()
                && FpsMatchMapRegistry.findByName(TYPE, map.getMapName()).orElse(null) == map;
    }

    /** The original host has no custom batch provider. Publish one native file under its management lock.
     * Prepare and exchange the idle instance before writing, so a failed write can restore the old owner. */
    static InfectedMap update(InfectedMap map, MapData data, String field, int removed) {
        var server = map.getServerLevel().getServer();
        if (InfectedMod.EXTENDED || !server.isSameThread() || !editable(map))
            throw new IllegalStateException("Infected map is locked");
        var before = INSTANCE.capturePayload(map);
        if (before.equals(data)) return map;
        var core = FPSMCore.getInstance();
        try (var reservation = ServerMapStorage.get(server).beginManagement(TYPE)) {
            InfectedMap next;
            try (var scope = com.cdp.codpattern.app.match.management.MapMutationResources
                    .reuseOnly(map.getMapTeams().replacementTeams().keySet())) {
                next = INSTANCE.create(map.getServerLevel(), map.getMapName(), data.areaData(), data);
            } catch (Exception failure) { throw new IllegalStateException("Cannot construct replacement", failure); }
            if (!INSTANCE.capturePayload(next).equals(data)) throw new IllegalArgumentException("Lossy spawn edit");
            boolean teams = false, rules = false;
            core.replaceIdleMap(map, next);
            try {
                map.getMapTeams().transferScoreboardTeamsTo(next.getMapTeams());
                teams = true;
                core.playerStateRules().transferIdleScope(map,next);
                rules = true;
                InfectedDefinition.originalEdit(before, field, removed,
                        () -> core.getFPSMDataManager().saveData(data, data.mapName(), true));
            } catch (RuntimeException | LinkageError failure) {
                try {
                    core.replaceIdleMap(next,map);
                    if (rules) core.playerStateRules().transferIdleScope(next,map);
                    if (teams) next.getMapTeams().transferScoreboardTeamsTo(map.getMapTeams());
                } catch (RuntimeException rollback) {
                    reservation.unresolved();
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
            next.match.deploymentChanged();
            return next;
        }
    }

    @Override public InfectedMap createMap(ServerLevel level, CommonModeMapData common, Object payload) {
        if (payload instanceof MapData data) return create(level, common.mapName(), common.areaData(), data);
        var map = new InfectedMap(level, common.mapName(), common.areaData());
        map.setMatchEndTeleportPoint(common.fallbackExitPoint().orElse(null));
        return map;
    }

    @Override public void save(BaseMap map, FPSMDataManager manager) {
        manager.saveData(capturePayload(map), map.getMapName(), true);
    }

    @Override public FPSMDataManager.DeleteStatus delete(String mapName, FPSMDataManager manager) {
        return manager.deleteData(MapData.class, mapName);
    }

    @Override public JsonObject captureDefinition(BaseMap map) {
        return MapDefinitionCodec.encode(MapData.CODEC, capturePayload(map));
    }

    @Override public InfectedMap createRenamed(ServerLevel level, JsonObject definition, String name) {
        var data = MapDefinitionCodec.decode(MapData.CODEC, MapDefinitionCodec.withName(definition, name));
        return create(level, name, data.areaData(), data);
    }

    @Override public void retire(BaseMap map) { ((InfectedMap) map).getMapTeams().retireCreatedScoreboardTeams(); }
}
