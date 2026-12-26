package com.cdp.infected;

import com.cdp.codpattern.app.match.editor.*;
import com.cdp.codpattern.app.match.port.ModeMapEditPort;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointKind;
import com.phasetranscrystal.fpsmatch.core.map.BaseTeam;

import java.util.List;
import java.util.Optional;

final class InfectedMapEditor implements ModeMapEditPort {
    private static final String INITIAL = SpawnPointKind.INITIAL.serializedName();
    static final ModeMapEditorSchema SCHEMA = new ModeMapEditorSchema() {
        @Override public List<PointLayerDefinition> pointLayers() {
            return List.of(new PointLayerDefinition(INITIAL, "mode.cdp_infected.spawn", true, true));
        }
        @Override public List<AreaLayerDefinition> areaLayers() { return List.of(); }
        @Override public List<ObjectFeatureDefinition> objectFeatures() {
            return ModeEndTeleportSupport.schema().objectFeatures();
        }
    };

    private final InfectedMap map;
    private final ModeMapEditPort end;

    InfectedMapEditor(InfectedMap map) {
        this.map = map;
        end = ModeEndTeleportSupport.editor(map::matchEndTeleportPoint, map::setMatchEndTeleportPoint);
    }

    @Override public boolean supportsPointLayer(String key) { return INITIAL.equals(key); }

    @Override public List<ModePointData> pointLayerPoints(String team, String key) {
        return team(team, key).stream().flatMap(t -> t.getSpawnPointsData().stream())
                .map(point -> ModePointData.fromSpawnPointData(INITIAL, point)).toList();
    }

    @Override public boolean addPointLayerPoint(String team, ModePointData point) {
        return team(team, point.layerKey()).filter(t -> map.isWaitingPhase())
                .map(t -> t.addSpawnPointDataIfAbsent(point.toDisplaySpawnPointData())).orElse(false);
    }

    @Override public Optional<ModePointData> removePointLayerPoint(String team, String key, int index) {
        return team(team, key).filter(t -> map.isWaitingPhase()).flatMap(t -> t.removeSpawnPointData(index))
                .map(point -> ModePointData.fromSpawnPointData(INITIAL, point));
    }

    @Override public void replacePointLayerPoints(String team, String key, List<ModePointData> points) {
        BaseTeam target = team(team, key).orElseThrow();
        target.setAllSpawnPointData(points.stream().map(ModePointData::toDisplaySpawnPointData).toList());
        target.clearPlayerSpawnPointAssignments();
    }

    private Optional<BaseTeam> team(String name, String key) {
        return supportsPointLayer(key) && ("survivors".equals(name) || "infected".equals(name))
                ? map.getMapTeams().getTeamByName(name) : Optional.empty();
    }

    @Override public boolean supportsObjectFeature(String key) { return end.supportsObjectFeature(key); }
    @Override public Optional<ModeObjectData> objectFeature(String key) { return end.objectFeature(key); }
    @Override public void setObjectFeature(String key, ModeObjectData value) { end.setObjectFeature(key, value); }
}
