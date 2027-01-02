package com.cdp.infected;

import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.runtime.termination.ForceEndCoordinator;
import com.cdp.codpattern.app.match.model.DeathContext;
import com.cdp.codpattern.app.match.model.JoinRoomRequest;
import com.cdp.codpattern.app.match.model.ModeRoomTickContext;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.app.match.deployment.*;
import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Edit;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.codpattern.network.map.*;
import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import com.google.gson.JsonParser;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import net.minecraft.world.phys.Vec3;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.MissingMappingsEvent;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.infected.InfectedProvider.SPAWN;
import static com.cdp.infected.InfectedRules.*;

@GameTestHolder(InfectedMod.ID)
@PrefixGameTestTemplate(false)
public final class InfectedGameTests {
    private InfectedGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 480)
    public static void editReloadAndPlay(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        test.assertTrue(level.getServer() instanceof GameTestServer, "Isolated GameTest only");
        String name = "in-" + UUID.randomUUID().toString().substring(0, 8);
        var home = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 54);
        for (int x = -1; x <= 12; x++)
            for (int z = -1; z <= 10; z++)
                level.setBlockAndUpdate(home.offset(x, -1, z), Blocks.STONE.defaultBlockState());
        var far = home.offset(11, 3, 9);
        level.setBlockAndUpdate(far, Blocks.STONE.defaultBlockState());
        var admin = player(level, "in-admin", true);
        var other = player(level, "in-other", true);
        var guest = player(level, "in-guest", false);
        var players = List.of(admin, other, guest);
        var online = onlinePlayers(level.getServer().getPlayerList());
        var seq = test.startSequence();
        move(admin, home);
        level.addNewPlayer(admin);
        move(other, home);
        level.addNewPlayer(other);
        var room = RoomId.of(InfectedMod.TYPE, name);
        seq.thenExecuteAfter(21, () -> checkHistorical(test, admin));
        seq.thenExecuteAfter(2, () -> {
            checkRetiredTool(test, admin);
            for (var source : List.of(ToolSource.KEY, ToolSource.MAIN_HAND, ToolSource.OFF_HAND)) {
                if (source.hand() != null) guest.setItemInHand(source.hand(), new ItemStack(
                        com.phasetranscrystal.fpsmatch.common.item.FPSMItemRegister.MAP_DEPLOYMENT_TOOL.get()));
                test.assertTrue(!DeploymentSessionService.authorized(guest, ToolKind.DEPLOYMENT, source), "Operator only");
            }
            guest.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            try (var client = open(test, admin, ToolSource.OFF_HAND)) {
                var held = admin.getOffhandItem();
                admin.setItemInHand(InteractionHand.OFF_HAND, held.copy());
                test.assertTrue(DeploymentSessionService.authorizedSession(admin) == null, "A new stack revokes access");
                admin.setItemInHand(InteractionHand.OFF_HAND, held);
                test.assertTrue(DeploymentSessionService.authorizedSession(admin) == null, "Session cannot be revived");
            }
            admin.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        });
        seq.thenExecuteAfter(22, () -> {
            try (var client = open(test, admin, ToolSource.MAIN_HAND)) {
                var creation = new DeploymentCreation(room.gameType(), name,
                        hit(level, home.below()), hit(level, far), null, null);
                var op = UUID.randomUUID();
                var sequence = client.submit("create", op, DeploymentCommands.create(creation));
                test.assertTrue(client.receipt(op, sequence).error().equals("queued")
                        && !FPSMCore.getInstance().isRegistered(room.gameType(), name), "Create must queue");
                client.flush();
                var result = client.receipt(op, sequence);
                test.assertTrue(result.success() && client.create(op, creation).equals(result), "Creation replay " + result);
                var view = client.read(room);
                test.assertTrue(view.first().equals(home.below()) && view.second().equals(far)
                        && view.elements().isEmpty(), "New baseline");
                test.assertTrue(!map(room).hasSafeSpawn(Side.INFECTED, admin), "Empty spawns cannot start");
            }
        });
        seq.thenExecuteAfter(22, () -> {
            try (var client = open(test, admin, ToolSource.OFF_HAND);
                 var peer = open(test, other, ToolSource.KEY)) {
                var view = client.read(room);
                var stale = peer.read(room);
                var edits = List.of(add(level, "a", "survivors", home.offset(1,0,1)),
                        add(level, "b", "survivors", home.offset(5,0,1)),
                        add(level, "c", "survivors", home.offset(9,0,1)));
                var result = save(test, client, view, null, edits, "");
                test.assertTrue(result.elements().size() == 3 && "not_ready".equals(
                        MapManagementService.deploymentSummary(admin.server,room,result.revision()).status()),
                        "Incomplete draft must remain editable");
                var staleDelta = new DeploymentDelta(room,stale.revision(),stale.fingerprint(),null,edits);
                var id = UUID.randomUUID();
                var seqId = peer.submit("save",id,DeploymentDeltaWire.encode(staleDelta));
                var reply = peer.receipt(id,seqId);
                if (reply.error().equals("queued")) {
                    peer.flush();
                    reply = peer.receipt(id,seqId);
                }
                test.assertTrue(reply.error().equals("stale") && peer.read(room).equals(result), "Stale " + reply);
            }
        });
        seq.thenExecuteAfter(22, () -> {
            try (var client = open(test, admin, ToolSource.KEY)) {
                var view = client.read(room);
                var first = view.elements().get(0);
                var rotated = new Element(first.id(),first.layer(),first.scope(),first.anchors(),47,0,first.fields());
                var edits = List.of(Edit.put(ROTATE, SPAWN, rotated, Map.of()),
                        add(level,"d","infected",home.offset(5,0,7)), add(level,"tmp","infected",home.offset(3,0,7)));
                view = save(test,client,view,null,edits,"");
                test.assertTrue(view.elements().get(0).yaw() == 47 && view.elements().size() == 5, "Rotate and add");
                var tmp = view.elements().get(4);
                var deletion = new Edit(DELETE, DeploymentDelta.Key.of(SPAWN,tmp),null,"",-1,Map.of(),Map.of());
                view = save(test,client,view,null,List.of(deletion),"");
                test.assertTrue(view.elements().size() == 4, "Delete one spawn");
            }
        });
        seq.thenExecuteAfter(22, () -> {
            try (var client = open(test, admin, ToolSource.OFF_HAND)) {
                var view = client.read(room);
                var old = view.elements().get(2);
                var next = home.offset(8,0,1);
                var moved = new Element(old.id(),old.layer(),old.scope(),Map.of("pos",next),old.yaw(),old.pitch(),old.fields());
                var move = Edit.put(MOVE,SPAWN,moved,Map.of("pos",hit(level,next.below())));
                var clear = new Edit(CLEAR,new DeploymentDelta.Key(SPAWN.section(),SPAWN.id(),"infected",""),
                        null,"",1,Map.of(),Map.of());
                view = save(test,client,view,null,List.of(move,clear,add(level,"new","infected",home.offset(5,0,7))),"");
                test.assertTrue(view.elements().get(2).anchors().get("pos").equals(next) && view.elements().size()==4,
                        "Move and clear by role");
                var fake = new Edit(ADD,new DeploymentDelta.Key(SPAWN.section(),SPAWN.id(),"infected","fake"),
                        new Element("fake",SPAWN.id(),"infected",Map.of("pos",home),0,0,Map.of()),"",-1,
                        Map.of(),Map.of("pos",UUID.randomUUID()));
                save(test,client,view,null,List.of(fake),"invalid_target");
                System.out.println("Infected PASS move, clear and add in one commit, forged point refused");
            }
        });
        seq.thenExecuteAfter(22, () -> {
            try (var client = open(test, admin, ToolSource.MAIN_HAND)) {
                var view = client.read(room);
                var shrink = home.offset(3,-1,0);
                var expanded = home.offset(-1,-1,-1);
                save(test,client,view,new DeploymentRange(shrink,far,hit(level,shrink),null),List.of(),"outside_range");
                var before = map(room);
                view = save(test,client,view,new DeploymentRange(expanded,far,hit(level,expanded),null),List.of(),"");
                test.assertTrue(before != map(room) && map(room).getMapArea().pos1().equals(expanded)
                        && view.first().equals(expanded), "Atomic replacement on resize");
            }
        });
        seq.thenExecuteAfter(22, () -> {
            try (var manager = new DeploymentClientGameTests(admin, ToolSource.KEY, ToolKind.MANAGEMENT)) {
                var target = new MapAdminData.EndPoint(level.dimension().location().toString(),home,37,0);
                var response = MapAdminRequestPacket.teleport(MapAdminRequestPacket.Operation.SAVE_END_POINT,
                        manager.session(), 2, room, MapManagementService.revision(admin.server,room),target).process(admin);
                test.assertTrue(response.code() == MapAdminResponsePacket.Code.OK &&
                        map(room).matchEndTeleportPoint().orElseThrow().getPosition().equals(home), "Set exit " + response);
                var clear = MapAdminRequestPacket.clearEndPoint(manager.session(),3,room,
                        MapManagementService.revision(admin.server,room)).process(admin);
                test.assertTrue(clear.code() == MapAdminResponsePacket.Code.OK && map(room).matchEndTeleportPoint().isEmpty(),
                        "Clear exit " + clear);
            }
            checkDisk(test, map(room));
        });
        var departing = player(level,"in-offline",false);
        seq.thenExecuteAfter(22, () -> checkGuards(test, admin, map(room), home, online, departing));
        // V2 admits up to eight requests per player in twenty ticks.
        seq.thenExecuteAfter(22, () -> checkRecovery(test, admin, map(room), home, online, departing));
        seq.thenExecuteAfter(22, () -> {
            var map = map(room);
            for (var p : players) {
                p.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                online.put(p.getUUID(), p);
                if (p == guest) level.addNewPlayer(p);
            }
            play(test, map, players, home, false);
            play(test, map, players, home, true);
            InfectedWriterGameTests.exercise(test);
            for (var p : players) {
                map.onPlayerLoggedOut(p);
                test.assertTrue(!map.containsJoinedPlayer(p.getUUID()), "Exit on disconnect");
            }
            if (Files.isRegularFile(java.nio.file.Path.of("infected-restart"))) {
                var historical = map(historicalRoom());
                play(test,historical,players,home,false);
                for (var p : players) historical.onPlayerLoggedOut(p);
                System.out.println("Infected PASS historical map playable after restart " + historical.roomId());
            }
            for (var p : players) online.remove(p.getUUID());
            System.out.println("Infected PASS unified permissions, held identity, NBT, V2 create/replay, stale, roles, "
                    + "rotate, delete, resize, reload, exit, disk conflicts, vote, convert, respawn, end, force");
        }).thenSucceed();
    }

    private static void checkRetiredTool(GameTestHelper test, ServerPlayer admin) {
        var items = ForgeRegistries.ITEMS;
        var retired = ResourceLocation.fromNamespaceAndPath(InfectedMod.ID, "deployment_tool");
        var bladeId = ResourceLocation.fromNamespaceAndPath(InfectedMod.ID, "throwing_blade");
        test.assertTrue(!items.containsKey(retired) && items.containsKey(bladeId), "Retire only the deployment tool");
        for (var path : List.of("/com/cdp/infected/InfectedDeployment.class",
                "/com/cdp/infected/client/LegacyDeploymentShortcut.class",
                "/assets/cdp_infected/models/item/deployment_tool.json"))
            test.assertTrue(InfectedGameTests.class.getResource(path) == null, "Obsolete tool resource " + path);

        class TestMapping extends MissingMappingsEvent.Mapping<net.minecraft.world.item.Item> {
            boolean ignored;
            TestMapping(ResourceLocation id) { super(items, items, id, 0); }
            @Override public void ignore() { ignored = true; super.ignore(); }
        }
        var oldEntry = new TestMapping(retired);
        var unrelated = new TestMapping(bladeId);
        var otherMod = new TestMapping(ResourceLocation.fromNamespaceAndPath("test", retired.getPath()));
        InfectedGear.missingItems(new MissingMappingsEvent(Registries.ITEM, items,
                List.of(oldEntry, unrelated, otherMod)));
        test.assertTrue(oldEntry.ignored && !unrelated.ignored && !otherMod.ignored, "Exact item mapping only");

        var marker = new CompoundTag();
        marker.putString("custom", "old");
        marker.putString("id", retired.toString());
        var saved = new CompoundTag();
        saved.putString("id", retired.toString());
        saved.putByte("Count", (byte) 1);
        saved.put("tag", marker.copy());
        var missing = ItemStack.of(saved);
        test.assertTrue(missing.isEmpty(), "A removed item must not become a usable tool");

        var blade = new ItemStack(items.getValue(bladeId), 2);
        blade.setTag(marker.copy());
        var roundtrip = ItemStack.of(blade.save(new CompoundTag()));
        test.assertTrue(roundtrip.is(blade.getItem()) && roundtrip.getCount() == 2 && marker.equals(roundtrip.getTag()),
                "The throwing blade and its custom data must survive");
        for (var source : List.of(ToolSource.MAIN_HAND, ToolSource.OFF_HAND)) {
            admin.setItemInHand(source.hand(), roundtrip.copy());
            test.assertTrue(!DeploymentSessionService.authorized(admin, ToolKind.DEPLOYMENT, source),
                    "Retired tool data on another item cannot authorize " + source);
            admin.setItemInHand(source.hand(), ItemStack.EMPTY);
        }
        System.out.println("Infected PASS retired ID, shortcut and model absent, stale stack empty, "
                + "throwing blade NBT retained, no held permission");
    }

    private static InfectedMap map(RoomId room) {
        return (InfectedMap) FPSMCore.getInstance().getMapByTypeWithName(room.gameType(),room.mapName()).orElseThrow();
    }

    private static DeploymentClientGameTests open(GameTestHelper test, ServerPlayer admin, ToolSource source) {
        var peer = new DeploymentClientGameTests(admin,source);
        var cap = peer.negotiate().get(InfectedMod.TYPE);
        test.assertTrue(cap != null && cap.access().equals(java.util.EnumSet.allOf(DeploymentDescriptor.Access.class)),
                "Negotiated " + source + " rights");
        return peer;
    }

    private static DeploymentPicking.Hit hit(ServerLevel level, BlockPos position) {
        return DeploymentPicking.trace(level, position.getCenter().add(0,3,0), new Vec3(0,-1,0));
    }

    private static Edit add(ServerLevel level, String id, String role, BlockPos feet) {
        var value = new Element(id,SPAWN.id(),role,Map.of("pos",feet),0,0,Map.of());
        return Edit.put(ADD, SPAWN, value, Map.of("pos",hit(level,feet.below())));
    }

    private static DeploymentView save(GameTestHelper test, DeploymentClientGameTests peer, DeploymentView view,
                                       DeploymentRange range, List<Edit> edits, String error) {
        var delta = new DeploymentDelta(view.room(),view.revision(),view.fingerprint(),range,edits);
        var op = UUID.randomUUID();
        var sequence = peer.submit("save",op,DeploymentDeltaWire.encode(delta));
        var queued = peer.receipt(op,sequence);
        test.assertTrue("queued".equals(queued.error()),"Save queue " + queued);
        peer.flush();
        var result = peer.receipt(op,sequence);
        test.assertTrue(result.error().equals(error),"Expected [" + error + "] got " + result);
        var after = peer.read(view.room());
        test.assertTrue(error.isEmpty() ? after.revision().equals(result.revision()) : after.equals(view),
                "Failed save must keep baseline " + result);
        return after;
    }

    private static RoomId historicalRoom() {
        try {
            var fixture = Files.readString(java.nio.file.Path.of("infected-before.json"));
            return RoomId.of(InfectedMod.TYPE, JsonParser.parseString(fixture).getAsJsonObject().get("mapName").getAsString());
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }

    /** Optional native map fixture supplied to a fresh GameTest directory before launch. */
    private static void checkHistorical(GameTestHelper test, ServerPlayer player) {
        var source = java.nio.file.Path.of("infected-before.json");
        if (!Files.isRegularFile(source)) return;
        try {
            var original = Files.readString(source);
            var expected = JsonParser.parseString(original).getAsJsonObject();
            var room = historicalRoom();
            var path = ServerMapStorage.get(player.server).paths().map(room.gameType(), room.mapName()).resolve("map.json");
            var data = MapDefinitionCodec.decode(InfectedStorage.MapData.CODEC, expected);
            test.assertTrue(InfectedStorage.INSTANCE.capturePayload(map(room)).equals(data)
                    && Files.readString(path).equals(original), "Cold-load native map without rewriting");
            try (var client = open(test,player,ToolSource.KEY)) {
                var base = client.read(room);
                var first = base.elements().get(0);
                test.assertTrue(base.elements().size() == data.infectedSpawns().size() + data.survivorSpawns().size()
                        && Files.readString(path).equals(original), "Historical point count and exact bytes");
                if (Files.exists(java.nio.file.Path.of("infected-restart"))) {
                    test.assertTrue(first.yaw() == 73 && map(room).hasSafeSpawn(Side.INFECTED, player)
                            && map(room).hasSafeSpawn(Side.SURVIVORS, player), "Cold restart lost edited layout");
                    System.out.println("Infected PASS cold restart " + room + " bytes preserved, safe spawns");
                } else {
                    var rotation = new Element(first.id(),first.layer(),first.scope(),first.anchors(),73,first.pitch(),first.fields());
                    save(test,client,base,null,List.of(Edit.put(ROTATE,SPAWN,rotation,Map.of())),"");
                    expected.getAsJsonArray("survivorSpawns").get(0).getAsJsonObject().addProperty("Yaw",73f);
                    test.assertTrue(JsonParser.parseString(Files.readString(path)).equals(expected),
                            "Unexpected native field changes after a single rotation");
                    System.out.println("Infected PASS legacy copy " + room + " only survivorSpawns[0].Yaw changed");
                }
            }
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }

    private static void checkGuards(GameTestHelper test, ServerPlayer admin, InfectedMap map, BlockPos home,
                                    Map<UUID, ServerPlayer> online, ServerPlayer guest) {
        var room = map.roomId();
        var remote = player(admin.server.getLevel(net.minecraft.world.level.Level.NETHER), "in-remote", true);
        try (var peer = open(test,remote,ToolSource.KEY)) {
            try {
                peer.read(room);
                throw new AssertionError("Cross-dimensional editing view");
            } catch (IllegalStateException denied) {
                test.assertTrue("wrong_dimension".equals(denied.getMessage()), "Cross-dimensional rejection " + denied);
            }
        }
        var permitted = new java.util.concurrent.atomic.AtomicBoolean(true);
        var editor = player(admin.serverLevel(), "in-revoked", permitted::get);
        move(editor,home);
        move(guest,home.offset(2,0,2));
        try (var peer = open(test,editor,ToolSource.KEY)) {
            var base = peer.read(room);
            var first = base.elements().get(0);
            var deletion = new Edit(DELETE,DeploymentDelta.Key.of(SPAWN,first),null,"",-1,Map.of(),Map.of());
            var delta = new DeploymentDelta(room,base.revision(),base.fingerprint(),null,List.of(deletion));
            test.assertTrue(peer.save(UUID.randomUUID(),delta).error().equals("queued"),"Pre-revocation queue");
            permitted.set(false);
            peer.flush();
            test.assertTrue(DeploymentSessionService.authorizedSession(editor)==null
                    && MapManagementService.revision(admin.server,room).equals(base.revision()), "Revoked writer");
            try (var client = open(test,admin,ToolSource.KEY)) {
                test.assertTrue(client.read(room).equals(base),"Revocation changed map");
                online.put(guest.getUUID(),guest);
                test.assertTrue(map.join(guest,JoinRoomRequest.autoTeam()).success(),"Waiting member");
                var occupied = client.read(room);
                test.assertTrue(!occupied.blocked().isEmpty()
                        && client.save(UUID.randomUUID(),delta).error().equals("write_blocked"),"Occupied edit");
                map.leave(guest);
                test.assertTrue(!map.termination().hasLease(room) && client.read(room).equals(base),
                        "Last waiting member left a deployment lock");
                System.out.println("Infected PASS wrong_dimension, revoked writer, waiting leave unlocked, occupied="
                        + occupied.blocked());
            }
        }
    }

    private static void checkRecovery(GameTestHelper test, ServerPlayer admin, InfectedMap map, BlockPos home,
                                      Map<UUID, ServerPlayer> online, ServerPlayer guest) {
        var room = map.roomId();
        try (var client = open(test,admin,ToolSource.KEY)) {
            var base = client.read(room);
            var first = base.elements().get(0);
            var deletion = new Edit(DELETE, DeploymentDelta.Key.of(SPAWN,first),null,"",-1,Map.of(),Map.of());
            var delta = new DeploymentDelta(room,base.revision(),base.fingerprint(),null,List.of(deletion));
            move(guest,home.offset(2,0,2));
            test.assertTrue(map.join(guest,JoinRoomRequest.autoTeam()).success(),"Waiting re-entry");
            online.remove(guest.getUUID());
            var service = map.termination();
            test.assertTrue(service.prepareOfflineDeparture(map,guest.getUUID()), "Offline departure");
            map.evictRecoveredMember(guest.getUUID());
            var recovery = client.read(room);
            test.assertTrue(!map.getMapTeams().hasMembers() && service.progress(room).offlinePending()==1
                    && !recovery.blocked().isEmpty() && client.save(UUID.randomUUID(),delta).error().equals("write_blocked"),
                    "Recovery edit " + recovery.blocked());
            online.put(guest.getUUID(),guest);
            var pending = client.read(room);
            test.assertTrue("recovery_pending".equals(pending.blocked())
                    && client.save(UUID.randomUUID(),delta).error().equals("write_blocked"), "Online recovery pending " + pending.blocked());
            test.assertTrue(service.recoverOnLogin(guest) && !service.playerPending(guest.getUUID()), "Login recovery");
            service.leave(guest);
            online.remove(guest.getUUID());
            map.resetGame();
            test.assertTrue(client.read(room).equals(base),"Unlock did not restore the baseline");
            System.out.println("Infected PASS offline=" + recovery.blocked() + ", online=" + pending.blocked()
                    + ", recovery unlocked");
        }
    }

    private static void checkDisk(GameTestHelper test, InfectedMap map) {
        var path = ServerMapStorage.get(map.getServerLevel().getServer()).paths()
                .map(InfectedMod.TYPE, map.mapName()).resolve("map.json");
        try {
            var manager = FPSMCore.getInstance().getFPSMDataManager();
            var original = Files.readString(path);
            var doc = JsonParser.parseString(original).getAsJsonObject();
            InfectedDefinition.INSTANCE.accept(doc);
            test.assertTrue(MapDefinitionCodec.decode(InfectedStorage.MapData.CODEC, doc)
                    .equals(InfectedStorage.INSTANCE.capturePayload(map)), "Reloaded native definition");
            doc.addProperty("foreign", "keep");
            doc.getAsJsonObject("areaData").addProperty("ext",true);
            var point = doc.getAsJsonArray("survivorSpawns").get(0).getAsJsonObject();
            point.addProperty("extension",42);
            try {
                Files.writeString(path,doc.toString());
                var report = manager.saveAll();
                test.assertTrue(report.failures().isEmpty() && Files.readString(path).equals(doc.toString()),
                        "Batch must retain the original text");
                point.addProperty("Yaw",123);
                Files.writeString(path,doc.toString());
                var conflict = manager.saveAll();
                test.assertTrue(conflict.failures().stream().anyMatch(e -> e.mode().equals(map.gameType())
                        && e.map().equals(map.mapName())) && Files.readString(path).equals(doc.toString()),
                        "Disk conflict cannot be overwritten");
            } finally { Files.writeString(path,original); }
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private static void play(GameTestHelper test, InfectedMap map, List<ServerPlayer> players, BlockPos home, boolean force) {
        var level = map.getServerLevel();
        int offset = 1;
        for (var p : players) {
            move(p, home.offset(offset, 0, 4));
            offset += 3;
            var result = map.join(p, JoinRoomRequest.autoTeam());
            test.assertTrue(result.success() && map.match.setPlayerReady(p, true), "Join " + result);
        }
        var vote = map.match.vote;
        var infectedFeet = home.offset(5,0,7);
        level.setBlockAndUpdate(infectedFeet.above(), Blocks.STONE.defaultBlockState());
        test.assertTrue(!vote.initiateStartVote(players.get(0).getUUID()), "Unsafe spawn must prevent start");
        level.setBlockAndUpdate(infectedFeet.above(), Blocks.AIR.defaultBlockState());
        test.assertTrue(vote.initiateStartVote(players.get(0).getUUID()), "Vote");
        long id = vote.activeId().orElseThrow();
        for (var p : players) vote.submitVoteResponse(p.getUUID(), id, true);
        test.assertTrue(map.match.phase() == InfectedMatch.Phase.COUNTDOWN && map.match.remaining() == 240,
                "Reveal delay");
        boolean tactical = !SurvivorLoadouts.load(level.getServer()).throwables().isEmpty();
        for (var p : players) {
            test.assertTrue(!p.getInventory().getItem(0).isEmpty() && !p.getInventory().getItem(1).isEmpty(),
                    "Opening primary and secondary");
            for (int slot : List.of(ThrowableInventoryService.SLOT_ONE, ThrowableInventoryService.SLOT_TWO))
                test.assertTrue(ThrowableInventoryService.getDisplayStack(p,slot).isEmpty() != tactical, "Optional LR Tactical");
        }
        System.out.println("Infected PASS opening guns and optional throwables=" + tactical);
        var ticks = new Ticks(map);
        ticks.advance(REVEAL_TICKS);
        test.assertTrue(map.isPlayingPhase(), "Play " + map.phaseName());
        var visible = Set.of("team", "infectedScore", "survivorsScore", "startVoteId", "canStartVote", "respawn",
                "mapDimension", "minimapMinX", "minimapMinZ", "minimapMaxX", "minimapMaxZ");
        for (var p : players) {
            var state = map.match.runtimeStateSnapshot(p);
            test.assertTrue(state.playerValues().keySet().equals(visible) && state.prompts().isEmpty()
                    && state.metrics().isEmpty(), "Minimap may expose arena bounds, never other player positions");
        }
        System.out.println("Infected PASS single-addon snapshots carry arena bounds only for minimap");
        var survivors = players.stream().filter(p -> map.side(p) == Side.SURVIVORS).toList();
        test.assertTrue(survivors.size() == 2, "Random opening infected");
        if (force) {
            var source = level.getServer().createCommandSourceStack();
            test.assertTrue(MapManagementService.forceEnd(source,map.roomId(),UUID.randomUUID()).outcome()
                    == ForceEndCoordinator.Outcome.STALE, "Stale force end");
            test.assertTrue(MapManagementService.forceEnd(source,map.roomId(),map.termination().generation(map.roomId())).outcome()
                    == ForceEndCoordinator.Outcome.COMPLETED, "Force end");
        } else {
            var killer = players.stream().filter(p -> map.side(p) == Side.INFECTED).findFirst().orElseThrow();
            var ctx = new DeathContext(killer.damageSources().playerAttack(killer), killer, Optional.of(killer));
            var first = survivors.get(0);
            int before = map.match.remaining();
            map.match.onPlayerDeath(first, ctx);
            test.assertTrue(map.side(first) == Side.INFECTED && !map.match.canFight(first.getUUID())
                    && map.match.remaining() == before + BONUS_TICKS, "Conversion and bonus");
            ticks.advance(RESPAWN_TICKS);
            test.assertTrue(map.match.canFight(first.getUUID()), "Infected respawn");
            map.match.onPlayerDeath(survivors.get(1), ctx);
            ticks.advance(1);
            test.assertTrue(map.match.phase() == InfectedMatch.Phase.ENDED, "Infected win");
            ticks.advance(RESULTS_TICKS);
        }
        test.assertTrue(map.match.waiting() && !map.recoveryBlocked()
                && players.stream().allMatch(p -> map.containsJoinedPlayer(p.getUUID()) && map.side(p) == Side.SURVIVORS
                    && !map.match.canFight(p.getUUID()) && !map.termination().playerPending(p.getUUID())),
                "End of match must return all members to the waiting room");
    }

    private static final class Ticks {
        final InfectedMap map;
        long time;
        Ticks(InfectedMap map) { this.map = map; }
        void advance(int count) {
            var level = map.getServerLevel();
            for (int i=0; i<count; i++) map.match.tick(new ModeRoomTickContext(level.getServer(),level,map.roomId(),++time));
        }
    }

    private static void move(ServerPlayer player, BlockPos feet) {
        player.moveTo(feet.getX()+.5, feet.getY(), feet.getZ()+.5, 0, 90);
        player.setOnGround(true);
    }

    public static ServerPlayer player(ServerLevel level, String name, boolean admin) {
        return player(level, name, () -> admin);
    }

    private static ServerPlayer player(ServerLevel level, String name, java.util.function.BooleanSupplier admin) {
        var p = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), name)) {
            @Override public boolean hasPermissions(int level) { return admin.getAsBoolean() && level <= 2; }
        };
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet) { }
            @Override public void send(Packet<?> packet, PacketSendListener listener) { }
        };
        p.connection = new ServerGamePacketListenerImpl(level.getServer(), connection, p) {
            @Override public void teleport(double x, double y, double z, float yaw, float pitch) { p.moveTo(x, y, z, yaw, pitch); }
            @Override public void teleport(double x, double y, double z, float yaw, float pitch, Set<RelativeMovement> flags) {
                p.moveTo(x, y, z, yaw, pitch);
            }
        };
        return p;
    }

    /** Supply the same online UUID lookup CDP uses on a dedicated server without creating remote clients. */
    @SuppressWarnings("unchecked")
    private static Map<UUID, ServerPlayer> onlinePlayers(PlayerList list) throws IllegalAccessException {
        for (var field : PlayerList.class.getDeclaredFields()) {
            String type = field.getGenericType().getTypeName();
            if (Map.class.isAssignableFrom(field.getType()) && type.contains("java.util.UUID") && type.contains("ServerPlayer")) {
                field.setAccessible(true);
                return (Map<UUID, ServerPlayer>) field.get(list);
            }
        }
        throw new IllegalStateException("Missing online player lookup");
    }
}
