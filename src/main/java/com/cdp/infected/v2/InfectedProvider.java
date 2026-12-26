package com.cdp.infected;

import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.*;
import com.cdp.codpattern.app.match.extension.ModeModule;
import com.cdp.codpattern.app.match.model.GameModeDefinition;
import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.infected.InfectedStorage.MapData;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;

import java.util.*;
import static com.cdp.infected.InfectedMod.*;

/** Loaded by name after checking the host API. This adds a provider to the existing mode. */
public final class InfectedProvider implements ModeModule, DeploymentProvider, DeploymentReader,
        DeploymentWriter, DeploymentValidator, InfectedDeployment.Bridge {
    @Override public net.minecraft.network.chat.Component submit(net.minecraft.server.level.ServerPlayer player,
            InfectedDeployment.Draft draft, int index, SpawnPointData addition) {
        return ToolEdits.submit(player,draft,index,addition);
    }

    static final ResourceLocation TOOL = ResourceLocation.fromNamespaceAndPath(ID, "deployment_tool");
    static final String KEY = InfectedMapEditor.SCHEMA.pointLayers().get(0).key();
    static final Layer SPAWN = new Layer("spawns", KEY, Scope.ROLE, List.of("survivors","infected"),
            Shape.POINT, Cardinality.MANY, 8192, Map.of("pos", Pick.STANDING), List.of(),
            EnumSet.of(Action.ADD, Action.MOVE, Action.ROTATE, Action.DELETE, Action.CLEAR), "spawns", "");
    private static final DeploymentDescriptor DESCRIPTION = new DeploymentDescriptor(TYPE,
            ResourceLocation.fromNamespaceAndPath(ID, TYPE), 1, true, true, List.of(SPAWN),
            EnumSet.allOf(Access.class), List.of(new DeploymentToolBinding(TOOL, TOOL,
                    Set.of(InteractionHand.MAIN_HAND), EnumSet.allOf(Access.class))));

    @Override public ResourceLocation id() { return ResourceLocation.fromNamespaceAndPath(ID, "extension"); }
    @Override public List<GameModeDefinition> definitions() { return List.of(); }
    @Override public List<DeploymentProvider> deploymentProviders() { return List.of(this); }
    @Override public DeploymentDescriptor descriptor() { return DESCRIPTION; }
    @Override public DeploymentReader reader() { return this; }
    @Override public Optional<DeploymentWriter> writer() { return Optional.of(this); }
    @Override public Optional<DeploymentValidator> validator() { return Optional.of(this); }

    @Override public DeploymentSummary summary(Context context) {
        var map = (InfectedMap) context.map();
        var counts = new ArrayList<DeploymentSummary.Count>();
        for (var side : InfectedRules.Side.values())
            counts.add(new DeploymentSummary.Count(KEY, side.id, map.team(side).getSpawnPointsData().size()));
        return new DeploymentSummary(counts, counts.stream().allMatch(c -> c.count() > 0) ? "ready" : "not_ready");
    }

    @Override public List<Element> read(Context context) {
        return elements(InfectedStorage.INSTANCE.capturePayload(context.map()), context.revision());
    }

    static List<Element> elements(MapData data, String revision) {
        var result = new ArrayList<Element>();
        for (String role : SPAWN.keys()) {
            var points = role.equals("survivors") ? data.survivorSpawns() : data.infectedSpawns();
            for (int n = 0; n < points.size(); n++) {
                var p = points.get(n);
                if (!p.getDimension().location().equals(data.levelName())) throw new IllegalArgumentException("Wrong arena");
                String id = role + "-" + n + "-" + revision;
                // Older tools wrote unbounded player rotation. Only the V2 view has an angle limit.
                float yaw = Math.abs(p.getYaw()) > 360 ? net.minecraft.util.Mth.wrapDegrees(p.getYaw()) : p.getYaw();
                float pitch = net.minecraft.util.Mth.clamp(p.getPitch(),-90f,90f);
                result.add(new Element(id,KEY,role,Map.of("pos",p.getPosition()),yaw,pitch,Map.of()));
            }
        }
        return List.copyOf(result);
    }

    @Override public Prepared prepare(Base base, Candidate candidate) {
        var disk = base.persisted().deepCopy();
        InfectedDefinition.INSTANCE.accept(disk);
        var old = MapDefinitionCodec.decode(MapData.CODEC,disk);
        if (!old.equals(MapDefinitionCodec.decode(MapData.CODEC,base.runtime()))
                || !base.dimension().equals(old.levelName().toString()) || !base.room().mapName().equals(old.mapName())
                || !elements(old,base.revision()).equals(base.elements()))
            throw new IllegalArgumentException("Stale Infected source");
        var area = new AreaData(candidate.first(),candidate.second());
        var bounds = MapDefinitionCodec.encode(AreaData.CODEC,area);
        InfectedDefinition.copyUnknown(disk.getAsJsonObject("areaData"),bounds,Set.of("Position1","Position2"));
        disk.add("areaData",bounds);
        var original = new HashMap<String,Element>();
        for (var e : base.elements()) original.put(e.id(),e);
        var ids = new HashSet<String>();
        for (String role : SPAWN.keys()) {
            var field = role.equals("survivors") ? InfectedDefinition.SURVIVORS : InfectedDefinition.INFECTED;
            var source = disk.getAsJsonArray(field);
            var records = new JsonArray();
            var nativeRows = new HashMap<String,JsonObject>();
            int index = 0;
            for (var e : base.elements()) if (role.equals(e.scope())) {
                nativeRows.put(e.id(), source.get(index++).getAsJsonObject());
            }
            for (var e : candidate.elements()) {
                if (!KEY.equals(e.layer()) || !SPAWN.keys().contains(e.scope()))
                    throw new IllegalArgumentException("Unknown role or layer");
                if (!role.equals(e.scope())) continue;
                if (!ids.add(e.id())) throw new IllegalArgumentException("Duplicate identity");
                var prior = nativeRows.get(e.id());
                var sourceElement = original.get(e.id());
                if (prior != null && e.equals(sourceElement)) {
                    records.add(prior.deepCopy());
                    continue;
                }
                var point = new SpawnPointData(net.minecraft.resources.ResourceKey.create(
                        net.minecraft.core.registries.Registries.DIMENSION,old.levelName()),e.anchors().get("pos"),
                        e.yaw(),e.pitch());
                var encoded = MapDefinitionCodec.encode(SpawnPointData.CODEC,point);
                if (prior != null) {
                    if (sourceElement.yaw() == e.yaw() && prior.has("Yaw")) encoded.add("Yaw",prior.get("Yaw"));
                    if (sourceElement.pitch() == e.pitch() && prior.has("Pitch")) encoded.add("Pitch",prior.get("Pitch"));
                }
                records.add(prior == null ? encoded : InfectedDefinition.retainPoint(prior,encoded));
            }
            if (candidate.touchedScopes().contains(new ScopeKey(KEY,role))
                    || candidate.touchedScopes().isEmpty() && candidate.touchedLayers().contains(KEY))
                disk.add(field,records);
        }
        var data = MapDefinitionCodec.decode(MapData.CODEC,disk);
        return new Prepared(disk,MapDefinitionCodec.encode(MapData.CODEC,data));
    }

    @Override public List<Issue> validate(Prepared prepared, Candidate candidate, Purpose purpose) {
        var bounds = new AreaData(candidate.first(),candidate.second()).getBlockInclusiveAABB();
        var present = new HashSet<String>();
        for (var e : candidate.elements()) {
            var p = e.anchors().get("pos");
            if (!bounds.contains(p.getCenter()) || !bounds.contains(p.above().getCenter()))
                return List.of(new Issue("outside","deploy.cdp_infected.excluded_points",List.of(),e.id(),"pos"));
            present.add(e.scope());
        }
        if (purpose == Purpose.START && !present.containsAll(SPAWN.keys()))
            return List.of(new Issue("not_ready","deploy.cdp_infected.need_both",List.of(),"",""));
        return List.of();
    }
}
