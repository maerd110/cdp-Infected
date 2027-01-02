package com.cdp.infected;

import com.cdp.codpattern.app.match.deployment.api.DeploymentValidator.Purpose;
import com.cdp.codpattern.app.match.deployment.api.DeploymentWriter.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.infected.InfectedStorage.MapData;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.*;

/** Detached V2 conversion test on a native 4,096-point legacy fixture. */
final class InfectedWriterGameTests {
    static void exercise(GameTestHelper test) {
        var level = test.getLevel();
        var source = new ArrayList<SpawnPointData>();
        for (int n=0; n<4096; n++) source.add(new SpawnPointData(level.dimension(),
                new BlockPos(n % 64, 64, n / 64), 721f, 0));
        var bounds = new AreaData(new BlockPos(0,63,0), new BlockPos(64,67,64));
        var data = new MapData(InfectedMod.TYPE,"detached",level.dimension().location(),bounds,
                source,List.of(),Optional.empty());
        var runtime = MapDefinitionCodec.encode(MapData.CODEC,data);
        var doc = runtime.deepCopy();
        doc.addProperty("extension","ok");
        var rows = doc.getAsJsonArray(InfectedDefinition.SURVIVORS);
        rows.get(17).getAsJsonObject().addProperty("identity",17);
        rows.get(17).getAsJsonObject().addProperty("Pitch",0);
        rows.get(17).getAsJsonObject().addProperty("Kind","INITIAL");
        long start = System.nanoTime();
        var original = InfectedProvider.elements(data,"revision");
        var base = new Base(RoomId.of(data.gameType(),data.mapName()),"revision",data.levelName().toString(),doc,runtime,original);
        var edited = new ArrayList<>(original);
        var old = edited.get(17);
        edited.set(17,new Element(old.id(),old.layer(),old.scope(),Map.of("pos",new BlockPos(64,64,64)),
                old.yaw(),old.pitch(),old.fields()));
        edited.remove(15);
        var candidate = new Candidate(bounds.pos1(),bounds.pos2(),edited,Set.of(old.layer()),Set.of());
        var writer = new InfectedProvider();
        long prepare = System.nanoTime();
        var value = writer.prepare(base,candidate);
        long validate = System.nanoTime();
        test.assertTrue(writer.validate(value,candidate,Purpose.SAVE).isEmpty(), "Batch validation");
        long finish = System.nanoTime();
        var required = writer.validate(value,candidate,Purpose.START);
        test.assertTrue(required.size() == 1 && "not_ready".equals(required.get(0).code())
                && "deployment.cdp_infected.infected.need_both".equals(required.get(0).translationKey()),
                "Missing-role validation in the shared workbench");
        var clipped = new Candidate(bounds.pos1(),new BlockPos(63,67,63),edited,Set.of(old.layer()),Set.of());
        var outside = writer.validate(value,clipped,Purpose.SAVE);
        test.assertTrue(outside.size() == 1 && "outside".equals(outside.get(0).code())
                && "deployment.cdp_infected.infected.excluded_points".equals(outside.get(0).translationKey()),
                "Out-of-range validation in the shared workbench");
        var row = value.persisted().getAsJsonArray(InfectedDefinition.SURVIVORS).get(16).getAsJsonObject();
        test.assertTrue(old.yaw()==1 && row.get("Yaw").getAsFloat()==721f && row.get("identity").getAsInt()==17
                && row.has("Pitch") && row.get("Kind").getAsString().equals("INITIAL")
                && rows.size()==4096 && value.persisted().has("extension"), "Identity of moved legacy spawn");
        System.out.printf("Infected 4096 points view/prepare/validate us=%d/%d/%d%n",
                (prepare-start)/1000,(validate-prepare)/1000,(finish-validate)/1000);
    }
}
