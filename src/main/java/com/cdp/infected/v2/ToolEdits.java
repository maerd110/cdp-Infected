package com.cdp.infected;

import com.cdp.codpattern.app.match.deployment.*;
import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.*;
import com.cdp.infected.InfectedDeployment.Draft;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

import java.util.*;
import java.util.function.Consumer;
import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.infected.InfectedDeployment.text;
import static com.cdp.infected.InfectedProvider.*;

final class ToolEdits {
    private ToolEdits() {}

    static Component submit(ServerPlayer player, Draft draft, int index, SpawnPointData point) {
        var handle = DeploymentAccess.open(player, TOOL, InteractionHand.MAIN_HAND).orElseThrow();
        boolean queued = false;
        try {
            UUID op = UUID.randomUUID();
            String name = draft.map == null ? draft.name : draft.map.getMapName();
            Consumer<DeploymentResult> done = result -> {
                try {
                    InfectedDeployment.completed(player,draft,op,name,index,point == null,result.success(),result.error());
                } finally { DeploymentAccess.close(player,handle); }
            };
            DeploymentResult result;
            if (draft.map == null) {
                var creation = new DeploymentCreation(InfectedMod.TYPE,name,draft.first,draft.second,null,null);
                result = DeploymentAccess.create(player,handle,op,creation,done);
            } else {
                var view = DeploymentAccess.read(player,handle,draft.map.roomId());
                if (!view.blocked().isEmpty()) return text("locked");
                if (!view.revision().equals(draft.revision)) return text("stale");
                var range = index < 0 ? new DeploymentRange(draft.a,draft.b,draft.first,draft.second) : null;
                List<Edit> edits = index < 0 ? List.of() : List.of(pointEdit(player,handle,view,draft,index,point));
                var delta = new DeploymentDelta(view.room(),view.revision(),view.fingerprint(),range,edits);
                result = DeploymentAccess.save(player,handle,op,delta,done);
            }
            queued = "queued".equals(result.error());
            if (!queued) return text("stale".equals(result.error()) ? "stale" : "save_failed");
            draft.pending = op;
            draft.expires = player.server.getTickCount() + 120;
            return text("waiting");
        } finally {
            if (!queued) DeploymentAccess.close(player,handle);
        }
    }

    private static Edit pointEdit(ServerPlayer player, DeploymentAccess.Handle handle, DeploymentView view,
                                  Draft draft, int index, SpawnPointData point) {
        String scope = draft.layer == InfectedDeployment.Layer.SURVIVORS ? "survivors" : "infected";
        var points = view.elements().stream().filter(e -> scope.equals(e.scope())).toList();
        if (point == null) return new Edit(DELETE,Key.of(SPAWN,points.get(index)),null,"",-1,Map.of(),Map.of());
        if (index < points.size()) {
            var old = points.get(index);
            if (!old.anchors().get("pos").equals(point.getPosition())) throw new IllegalArgumentException("Stale point");
            var rotated = new Element(old.id(),KEY,scope,old.anchors(),point.getYaw(),old.pitch(),Map.of());
            return Edit.put(ROTATE,SPAWN,rotated,Map.of());
        }
        var proof = DeploymentAccess.toolPoint(player,handle,view.room(),KEY,"pos",point.getPosition());
        var added = new Element(UUID.randomUUID().toString(),KEY,scope,Map.of("pos",proof.position()),
                point.getYaw(),point.getPitch(),Map.of());
        return new Edit(ADD,Key.of(SPAWN,added),added,"",-1,Map.of(),Map.of("pos",proof.proof()));
    }
}
