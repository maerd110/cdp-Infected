package com.cdp.infected;

import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.runtime.termination.ForceEndCoordinator;
import com.cdp.codpattern.app.match.model.DeathContext;
import com.cdp.codpattern.app.match.model.JoinRoomRequest;
import com.cdp.codpattern.app.match.model.ModeRoomTickContext;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.infected.InfectedDeployment.Action;
import com.mojang.authlib.GameProfile;
import com.phasetranscrystal.fpsmatch.common.item.tool.ToolInteractionAction;
import com.phasetranscrystal.fpsmatch.common.item.tool.ToolInteractionHit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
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

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;


import static com.cdp.infected.InfectedDeployment.current;
import static com.cdp.infected.InfectedRules.*;

@GameTestHolder(InfectedMod.ID)
@PrefixGameTestTemplate(false)
public final class InfectedGameTests {
    private InfectedGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 480)
    public static void editReloadAndPlay(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        test.assertTrue(level.getServer() instanceof GameTestServer, "Isolated GameTest only");
        boolean extended = InfectedDeployment.bridge != null;
        test.assertTrue(extended != Boolean.getBoolean("infected.test.original"), "Wrong host generation");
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
        seq.thenExecuteAfter(2, () -> {
            var tool = new ItemStack(InfectedDeployment.ITEM.get());
            tool.getOrCreateTag();
            admin.setItemInHand(InteractionHand.MAIN_HAND, tool);
            var emptyTagDraft = current(admin);
            test.assertTrue(emptyTagDraft != null && current(admin) == emptyTagDraft, "Empty NBT keeps the draft");
            tool.getOrCreateTag().putString("custom", "old");
            test.assertTrue(current(admin) != emptyTagDraft, "Changed NBT invalidates the draft");
            for (var p : players) p.setItemInHand(InteractionHand.MAIN_HAND, tool.copy());
            test.assertTrue(current(guest) == null, "Operator permission");
            var session = current(admin).session;
            admin.getMainHandItem().getOrCreateTag().putInt("v", 1);
            InfectedDeployment.act(admin, session, Action.NAME, "stale");
            test.assertTrue(current(admin).name.isEmpty(), "Changed tool identity");
            mark(admin, home.below(), false);
            mark(admin, far, true);
            test.assertTrue(current(admin).a != null && current(admin).b != null, "Server traces corners");
            act(admin, Action.SAVE, name);
            test.assertTrue(extended == (current(admin).pending != null), "Queued creation");
        });
        seq.thenExecuteAfter(22, () -> {
            test.assertTrue(current(admin).map != null, "Creation " + current(admin).status.getString());
            act(other, Action.NEXT_MAP, "");
            mark(admin, home.offset(1,-1,1), false);
        });
        seq.thenExecuteAfter(22, () -> {
            test.assertTrue(current(admin).saved.survivorSpawns().size() == 1, "First spawn " + current(admin).status.getString());
            act(other, Action.SURVIVORS, "");
            test.assertTrue(current(other).layer == InfectedDeployment.Layer.BOUNDS, "Stale administrator");
            mark(admin, home.offset(5,-1,1), false);
        });
        seq.thenExecuteAfter(22, () -> mark(admin, home.offset(9,-1,1), false));
        seq.thenExecuteAfter(22, () -> {
            act(admin, Action.INFECTED, "");
            mark(admin, home.offset(5,-1,7), false);
        });
        seq.thenExecuteAfter(22, () -> {
            var draft = current(admin);
            var map = draft.map;
            test.assertTrue(draft.saved.survivorSpawns().size() == 3 && draft.saved.infectedSpawns().size() == 1,
                    "Role counts " + draft.status.getString());
            act(admin,Action.BOUNDS,"");
            mark(admin, home.offset(3,-1,0), false);
            mark(admin, far, true);
            act(admin,Action.SAVE,"");
            test.assertTrue(draft.pending == null && draft.map == map && map.getMapArea().pos1().equals(home.below()),
                    "Do not crop spawns");
            test.assertTrue("old".equals(admin.getMainHandItem().getTag().getString("custom")), "Legacy NBT");
            mark(admin, home.offset(-1,-1,-1), false);
            act(admin,Action.SAVE,"");
        });
        seq.thenExecuteAfter(22, () -> {
            var draft = current(admin);
            var map = draft.map;
            test.assertTrue(map.getMapArea().pos1().equals(home.offset(-1,-1,-1))
                    && draft.saved.areaData().equals(map.getMapArea()), "Area replacement " + draft.status.getString());
            var path = ServerMapStorage.get(level.getServer()).paths().map(InfectedMod.TYPE, name).resolve("map.json");
            try {
                var doc = com.google.gson.JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                InfectedDefinition.INSTANCE.accept(doc);
                test.assertTrue(com.cdp.codpattern.app.match.persistence.MapDefinitionCodec.decode(
                        InfectedStorage.MapData.CODEC, doc).equals(draft.saved), "Reloaded native definition");
                doc.addProperty("foreign", "keep");
                doc.getAsJsonObject("areaData").addProperty("ext", true);
                var rows = doc.getAsJsonArray("survivorSpawns");
                rows.get(2).getAsJsonObject().addProperty("tail", 42);
                var updated = com.cdp.codpattern.app.match.persistence.MapDefinitionCodec.encode(InfectedStorage.MapData.CODEC, draft.saved);
                updated.getAsJsonArray("survivorSpawns").remove(1);
                InfectedDefinition.originalEdit(draft.saved,"survivorSpawns",1,
                        () -> InfectedDefinition.INSTANCE.preserveExtensions(doc, updated));
                test.assertTrue(updated.has("foreign") && updated.getAsJsonObject("areaData").has("ext")
                        && updated.getAsJsonArray("survivorSpawns").get(1).getAsJsonObject().get("tail").getAsInt()==42,
                        "Extension ownership");
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            for (var p : players) {
                p.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                online.put(p.getUUID(), p);
                if (p != admin) level.addNewPlayer(p);
            }
            play(test, map, players, home, false);
            play(test, map, players, home, true);
            if (extended) InfectedWriterGameTests.exercise(test);
            for (var p : players) {
                map.onPlayerLoggedOut(p);
                test.assertTrue(!map.containsJoinedPlayer(p.getUUID()), "Exit on disconnect");
                online.remove(p.getUUID());
            }
            System.out.println("Infected PASS extended=" + extended + " tool, NBT, stale, bounds, reload, unknown, vote, convert, respawn, end, force");
        }).thenSucceed();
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
        test.assertTrue(vote.initiateStartVote(players.get(0).getUUID()), "Vote");
        long id = vote.activeId().orElseThrow();
        for (var p : players) vote.submitVoteResponse(p.getUUID(), id, true);
        var ticks = new Ticks(map);
        ticks.advance(REVEAL_TICKS);
        test.assertTrue(map.isPlayingPhase(), "Play " + map.phaseName());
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

    private static void act(ServerPlayer p, Action action, String value) {
        InfectedDeployment.act(p, current(p).session, action, value);
    }

    private static void move(ServerPlayer player, BlockPos feet) {
        player.moveTo(feet.getX()+.5, feet.getY(), feet.getZ()+.5, 0, 90);
        player.setOnGround(true);
    }

    private static void mark(ServerPlayer p, BlockPos block, boolean second) {
        move(p,block.above());
        InfectedDeployment.ITEM.get().handleWorldInteraction(p, p.getMainHandItem(),
                second ? ToolInteractionAction.RIGHT_CLICK_BLOCK : ToolInteractionAction.LEFT_CLICK_BLOCK,
                ToolInteractionHit.fromClicked(block, Direction.UP));
    }

    public static ServerPlayer player(ServerLevel level, String name, boolean admin) {
        var p = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), name)) {
            @Override public boolean hasPermissions(int level) { return admin && level <= 2; }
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
