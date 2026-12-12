package com.cdp.infected;

import com.cdp.codpattern.adapter.forge.network.ModNetworkChannel;
import com.cdp.codpattern.app.match.model.*;
import com.cdp.codpattern.app.match.port.*;
import com.cdp.codpattern.app.match.runtime.vote.RoomVoteEngine.FailureReason;
import com.cdp.codpattern.app.tdm.model.TdmGamePhase;
import com.cdp.codpattern.app.tdm.service.CombatRegenService;
import com.cdp.codpattern.app.tdm.service.KillFeedService;
import com.cdp.codpattern.config.tdm.CodTdmConfig;
import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import com.cdp.codpattern.fpsmatch.room.PlayerInfo;
import com.cdp.codpattern.network.match.GamePhasePacket;
import com.mojang.logging.LogUtils;
import com.phasetranscrystal.fpsmatch.core.data.SpawnSelectionReason;
import com.phasetranscrystal.fpsmatch.core.map.SpawnSafetyValidator;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.cdp.infected.InfectedRules.*;
import static com.cdp.infected.InfectedRules.Side.*;

final class InfectedMatch implements ModeRoomTickPort, ModeCombatEventPort, ModeRespawnPolicyPort,
        ModeKitDistributionPort, ModeRuntimeStatePort, ReadyStatePort {
    enum Phase { WAITING, COUNTDOWN, PLAYING, ENDED }

    private final InfectedMap map;
    final InfectedVote vote;
    private final Set<UUID> ready = new HashSet<>();
    private final Set<UUID> alive = new HashSet<>();
    private final Map<UUID, Integer> respawns = new HashMap<>();
    private final Map<UUID, Integer> regenCooldowns = new HashMap<>();
    private final Map<UUID, Stats> stats = new HashMap<>();
    private Phase phase = Phase.WAITING;
    private int phaseTicks;
    private UUID generation;
    private UUID armedInfected;
    private UUID finalSurvivor;
    private InfectedRules rules;
    private Side winner;

    private static final class Stats {
        int kills, deaths, streak, best;
        void kill() { kills++; best = Math.max(best, ++streak); }
        void die() { deaths++; streak = 0; }
    }

    InfectedMatch(InfectedMap map) {
        this.map = map;
        vote = new InfectedVote(map, this);
    }

    @Override public RoomId roomId() { return map.roomId(); }
    @Override public String mapName() { return map.mapName(); }
    @Override public String gameType() { return map.gameType(); }
    @Override public String modeDisplayNameKey() { return map.modeDisplayNameKey(); }
    Phase phase() { return phase; }
    boolean waiting() { return phase == Phase.WAITING; }
    int remaining() { return phase == Phase.PLAYING ? rules.remaining() : phaseTicks; }
    private boolean current() { return generation != null && !map.recoveryBlocked() && map.termination().valid(roomId(), generation); }
    boolean canFight(UUID id) { return phase == Phase.PLAYING && alive.contains(id) && current(); }

    boolean isOrdinarySurvivor(ServerPlayer victim) {
        UUID id = victim.getUUID();
        if (id.equals(finalSurvivor) || !canFight(id) || map.side(victim) != SURVIVORS) return false;
        // The final survivor can change during the same tick as a conversion.
        return members().stream().anyMatch(player -> player != victim && alive.contains(player.getUUID())
                && map.side(player) == SURVIVORS);
    }

    List<ServerPlayer> members() {
        return map.onlineRoster().stream().filter(player -> !map.termination().playerPending(player.getUUID())).toList();
    }

    void broadcast(String key, Object... args) {
        var message = Component.translatable(key, args);
        members().forEach(player -> player.sendSystemMessage(message));
    }

    private void phase(Phase next, int ticks) {
        phase = next;
        phaseTicks = ticks;
        var packet = new GamePhasePacket(next.name(), remaining());
        members().forEach(player -> ModNetworkChannel.sendToPlayer(packet, player));
        map.publish();
    }

    @Override public void initializeReadyState(ServerPlayer player) {
        ready.remove(player.getUUID());
        vote.cancel();
    }

    void deploymentChanged() {
        ready.clear();
        vote.cancel();
        map.publish();
    }

    @Override public boolean setPlayerReady(ServerPlayer p, boolean value) {
        if (p == null || !waiting() || !map.containsJoinedPlayer(p.getUUID()) || map.recoveryBlocked()) return false;
        if (value) ready.add(p.getUUID());
        else { ready.remove(p.getUUID()); vote.cancel(); }
        map.publish();
        return true;
    }

    void remove(UUID id) {
        vote.memberLeft(id);
        ready.remove(id);
        alive.remove(id);
        respawns.remove(id);
        regenCooldowns.remove(id);
        stats.remove(id);
        if (id.equals(armedInfected)) armedInfected = null;
    }

    FailureReason startProblem(List<ServerPlayer> players) {
        if (!waiting() || map.recoveryBlocked()) return FailureReason.NOT_WAITING;
        if (players.size() < 2) return FailureReason.MIN_PLAYERS;
        if (players.size() != map.playerCount() || !ready.containsAll(InfectedVote.ids(players)))
            return FailureReason.PLAYERS_NOT_READY;
        return null;
    }

    boolean validStartDeployment() {
        var players = members();
        if (players.isEmpty()) return false;
        var level = map.getServerLevel();
        for (Side side : Side.values()) {
            if (map.team(side).getSpawnPointsData().stream().noneMatch(point ->
                    point.getDimension().equals(level.dimension()) && map.getMapArea().getBlockInclusiveAABB()
                            .contains(net.minecraft.world.phys.Vec3.atBottomCenterOf(point.getPosition()))
                            && SpawnSafetyValidator.isSafe(level, players.get(0), point))) {
                broadcast("message.cdp_infected.missing_spawn", Component.translatable("team.cdp_infected." + side.id));
                return false;
            }
        }
        return true;
    }

    void begin(Set<UUID> voters) {
        var players = members();
        if (!voters.equals(InfectedVote.ids(players)) || startProblem(players) != null || !validStartDeployment()) {
            broadcast("message.codpattern.game.vote_failed");
            return;
        }
        try {
            var loadouts = SurvivorLoadouts.load(map.getServerLevel().getServer());
            if (loadouts.primary().isEmpty() || loadouts.secondary().isEmpty()) {
                broadcast("message.cdp_infected.missing_survivor_guns");
                return;
            }
            generation = map.termination().begin(roomId(), voters, map.matchEndTeleportPoint().orElse(null));
            rules = new InfectedRules();
            map.markStarted(true);
            map.team(SURVIVORS).randomSpawnPoints();
            for (var player : players) {
                stats.put(player.getUUID(), new Stats());
                if (!spawn(player, true)) throw new IllegalStateException("No safe opening spawn for " + player.getScoreboardName());
                loadouts.equip(player);
            }
            phase(Phase.COUNTDOWN, REVEAL_TICKS);
        } catch (RuntimeException failure) {
            abort(failure);
        }
    }

    void closeUse(ServerPlayer player) {
        if (generation == null) return;
        player.stopUsingItem();
        ThrowableInventoryService.abortSession(player, true);
    }

    private boolean spawn(ServerPlayer player, boolean opening) {
        closeUse(player);
        player.stopRiding();
        player.setCamera(player);
        player.setGameMode(GameType.ADVENTURE);
        var reason = opening ? SpawnSelectionReason.ROUND_START : SpawnSelectionReason.RESPAWN;
        if (!map.teleportPlayerToSpawnPoint(player, reason)) {
            player.setGameMode(GameType.SPECTATOR);
            return false;
        }
        player.setHealth(player.getMaxHealth());
        player.getFoodData().setFoodLevel(20);
        player.clearFire();
        player.fallDistance = 0;
        player.setInvulnerable(false);
        map.termination().registerRoundInventory(player);
        if (!opening) InfectedGear.equip(map, player);
        setAlive(player, true);
        return true;
    }

    private void setAlive(ServerPlayer player, boolean living) {
        if (living) alive.add(player.getUUID());
        else alive.remove(player.getUUID());
        map.getMapTeams().getTeamByPlayer(player).flatMap(team -> team.getPlayerData(player.getUUID()))
                .ifPresent(data -> data.setLiving(living));
    }

    private void chooseInfected(List<ServerPlayer> candidates, boolean first) {
        var chosen = candidates.get(map.getServerLevel().getRandom().nextInt(candidates.size()));
        map.infect(chosen);
        if (first) armedInfected = chosen.getUUID();
        else {
            closeUse(chosen);
            InfectedGear.equip(map, chosen);
        }
        broadcast("message.cdp_infected.first", chosen.getDisplayName());
    }

    @Override public void tick(ModeRoomTickContext context) {
        if (!roomId().equals(context.roomId())) return;
        if (map.recoveryBlocked()) { vote.cancel(); return; }
        if (waiting()) { vote.tick(); return; }
        if (!current()) return;
        try {
            var players = members();
            if (players.isEmpty()) { map.resetGame(); return; }
            if (phase == Phase.COUNTDOWN || phase == Phase.PLAYING) keepPlayersInArena(players);
            switch (phase) {
                case COUNTDOWN -> {
                    if (players.size() < 2) { end(SURVIVORS); return; }
                    if (--phaseTicks <= 0) {
                        chooseInfected(players, true);
                        phase(Phase.PLAYING, 0);
                    }
                }
                case PLAYING -> tickPlaying(players);
                case ENDED -> { if (--phaseTicks <= 0) map.resetGame(); }
                default -> {}
            }
        } catch (RuntimeException failure) {
            abort(failure);
        }
    }

    private void keepPlayersInArena(List<ServerPlayer> players) {
        var bounds = map.getMapArea().getBlockInclusiveAABB();
        for (var player : players) {
            if (!alive.contains(player.getUUID()) || (player.serverLevel() == map.getServerLevel()
                    && bounds.contains(player.position()))) continue;
            if (!map.teleportPlayerToRoundStartPoint(player)) throw new IllegalStateException("No safe return to arena");
            player.fallDistance = 0;
        }
    }

    private void tickPlaying(List<ServerPlayer> players) {
        var survivors = players.stream().filter(p -> map.side(p) == SURVIVORS).toList();
        int infected = players.size() - survivors.size();
        rules.tick();
        if (infected == 0 && survivors.size() > 1 && rules.remaining() > 0) {
            chooseInfected(survivors, false);
            map.publish();
            return;
        }
        Side result = rules.winner(survivors.size(), infected);
        if (result != null) { end(result); return; }
        if (survivors.size() == 1 && finalSurvivor == null) {
            var last = survivors.get(0);
            finalSurvivor = last.getUUID();
            InfectedGear.lastStand(map, last);
            broadcast("message.cdp_infected.final_survivor", last.getDisplayName());
        }
        CombatRegenService.tick(regenCooldowns, survivors, respawns.keySet(), true, CodTdmConfig.getConfig());
        for (var player : players) {
            UUID id = player.getUUID();
            Integer ticks = respawns.get(id);
            if (ticks == null) continue;
            if (ticks > 1) respawns.put(id, ticks - 1);
            else if (spawn(player, false)) { respawns.remove(id); map.syncRuntimeState(player); }
            else respawns.put(id, TICKS);
        }
        if (rules.remaining() % TICKS == 0) players.forEach(map::syncRuntimeState);
    }

    private void end(Side side) {
        winner = side;
        respawns.clear();
        regenCooldowns.clear();
        phase(Phase.ENDED, RESULTS_TICKS);
        broadcast("hud.cdp_infected.winner." + side.id);
    }

    void stop() {
        for (var player : map.onlineRoster()) {
            closeUse(player);
            map.resetAffiliation(player);
            ModNetworkChannel.sendToPlayer(new GamePhasePacket(Phase.WAITING.name(), 0), player);
        }
        map.getMapTeams().removeOfflinePlayers();
        vote.cancel();
        ready.clear();
        stats.clear();
        alive.clear();
        respawns.clear();
        regenCooldowns.clear();
        generation = null;
        rules = null;
        winner = null;
        finalSurvivor = null;
        armedInfected = null;
        phase = Phase.WAITING;
        phaseTicks = 0;
    }

    private void abort(RuntimeException failure) {
        LogUtils.getLogger().error("Infected room {} aborted", roomId().encode(), failure);
        broadcast("message.cdp_infected.aborted");
        map.resetGame();
    }

    @Override public DamageDecision onPlayerHurt(ServerPlayer victim, DamageContext context) {
        if (waiting()) return DamageDecision.passThrough();
        if (!canFight(victim.getUUID()) || context.attacker().filter(p -> p != victim &&
                (!canFight(p.getUUID()) || map.side(p) == map.side(victim))).isPresent()) return DamageDecision.cancel();
        if (context.amount() > 0 && map.side(victim) == SURVIVORS) {
            CombatRegenService.onPlayerDamaged(regenCooldowns, victim, CodTdmConfig.getConfig());
        }
        return DamageDecision.passThrough();
    }

    @Override public DeathDecision onPlayerDeath(ServerPlayer victim, DeathContext context) {
        if (waiting() || !current()) return DeathDecision.passThrough();
        if (canFight(victim.getUUID())) eliminate(victim, context);
        return DeathDecision.cancelAndRestoreHealth();
    }

    private void eliminate(ServerPlayer victim, DeathContext context) {
        UUID id = victim.getUUID();
        regenCooldowns.remove(id);
        Side victimSide = map.side(victim);
        var killer = context.killer().filter(p -> canFight(p.getUUID())
                && p != victim && map.side(p) != victimSide).orElse(null);
        closeUse(victim);
        if (id.equals(armedInfected)) armedInfected = null;
        if (stats.containsKey(id)) stats.get(id).die();
        if (killer != null && stats.containsKey(killer.getUUID())) stats.get(killer.getUUID()).kill();
        KillFeedService.broadcast(victim, killer, TdmGamePhase.PLAYING,
                packet -> members().forEach(player -> ModNetworkChannel.sendToPlayer(packet, player)));

        if (victimSide == SURVIVORS) {
            map.infect(victim);
            InfectedGear.clearLastStand(victim);
            int bonus = rules.infectedSurvivor();
            broadcast("message.cdp_infected.converted", victim.getDisplayName());
            if (bonus > 0) broadcast("message.cdp_infected.bonus", bonus / TICKS);
            if (killer != null && killer.getUUID().equals(armedInfected)) {
                armedInfected = null;
                closeUse(killer);
                InfectedGear.equip(map, killer);
            }
        }
        setAlive(victim, false);
        victim.setGameMode(GameType.SPECTATOR);
        respawns.put(id, RESPAWN_TICKS);
        Side result = rules.winner(map.team(SURVIVORS).getPlayerCount(), map.team(INFECTED).getPlayerCount());
        if (result == null) map.publish();
        else end(result);
    }

    @Override public void onPlayerRespawn(ServerPlayer player, PlayerRespawnContext context) {
        if (phase != Phase.PLAYING || !current() || map.side(player) != INFECTED || !respawns.containsKey(player.getUUID())) return;
        player.setGameMode(GameType.SPECTATOR);
    }

    @Override public void onBackpackSelected(ServerPlayer player, int backpackId) {}

    PlayerInfo playerInfo(ServerPlayer player) {
        UUID id = player.getUUID();
        var record = stats.get(id);
        return new PlayerInfo(id, player.getScoreboardName(), ready.contains(id), record == null ? 0 : record.kills,
                record == null ? 0 : record.deaths, record == null ? 0 : record.best,
                waiting() || alive.contains(id), false, player.latency);
    }

    @Override public ModeRuntimeStateSnapshot runtimeStateSnapshot(ServerPlayer viewer) {
        var values = new LinkedHashMap<String, ModePlayerValue>();
        var side = map.side(viewer);
        values.put("team", ModePlayerValue.ofString(side == null ? "" : side.id));
        for (Side team : Side.values()) values.put(team.id + "Score", ModePlayerValue.ofInt(map.team(team).getPlayerCount()));
        long voteId = vote.activeId().orElse(0);
        values.put("startVoteId", ModePlayerValue.ofLong(voteId));
        values.put("canStartVote", ModePlayerValue.ofBoolean(voteId == 0 && startProblem(members()) == null));
        if (winner != null) values.put("winner", ModePlayerValue.ofString(winner.id));
        values.put("respawn", ModePlayerValue.ofInt(respawns.getOrDefault(viewer.getUUID(), 0)));
        values.put("mapDimension", ModePlayerValue.ofString(map.dimensionId()));
        if (phase == Phase.PLAYING) {
            var bounds = map.getMapArea().getBlockInclusiveAABB();
            values.put("minimapMinX", ModePlayerValue.ofInt((int) bounds.minX));
            values.put("minimapMinZ", ModePlayerValue.ofInt((int) bounds.minZ));
            values.put("minimapMaxX", ModePlayerValue.ofInt((int) bounds.maxX));
            values.put("minimapMaxZ", ModePlayerValue.ofInt((int) bounds.maxZ));
        }
        return new ModeRuntimeStateSnapshot(roomId().encode(), voteId == 0 ? phase.name() : "START_VOTE",
                remaining(), List.of(), values, List.of(), map.getServerLevel().getGameTime());
    }
}
