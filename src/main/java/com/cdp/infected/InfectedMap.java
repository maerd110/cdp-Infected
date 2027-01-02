package com.cdp.infected;

import com.cdp.codpattern.adapter.forge.network.ModNetworkChannel;
import com.cdp.codpattern.app.match.ModeRoomBackedMap;
import com.cdp.codpattern.app.match.deployment.DeploymentPicking;
import com.cdp.codpattern.app.match.ModeRoomHandle;
import com.cdp.codpattern.app.match.model.*;
import com.cdp.codpattern.app.match.model.result.ModeOperationResult;
import com.cdp.codpattern.app.match.port.*;
import com.cdp.codpattern.app.match.runtime.termination.ForceEndContext;
import com.cdp.codpattern.app.match.runtime.termination.ModeForceEndHandler;
import com.cdp.codpattern.app.match.runtime.termination.RoomTerminationService;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.fpsmatch.room.CodTdmRoomManager;
import com.cdp.codpattern.network.match.GamePhasePacket;
import com.cdp.codpattern.network.match.ModeRuntimeStatePacket;
import com.mojang.logging.LogUtils;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.map.BaseMap;
import com.phasetranscrystal.fpsmatch.core.map.BaseTeam;
import com.phasetranscrystal.fpsmatch.core.map.EndTeleportMap;
import com.phasetranscrystal.fpsmatch.core.map.SpawnSafetyValidator;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.Team;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.cdp.infected.InfectedRules.Side;
import static com.cdp.infected.InfectedRules.Side.INFECTED;
import static com.cdp.infected.InfectedRules.Side.SURVIVORS;

public final class InfectedMap extends BaseMap implements ModeRoomBackedMap, EndTeleportMap<InfectedMap>,
        ModeRoomReadPort, ModeRoomEvictionPort, ModeForceEndHandler {
    static final int CAPACITY = 18;
    private final RoomId id;
    private final ModeRoomHandle handle;
    final InfectedMatch match;
    private final InfectedRoster roster;
    private SpawnPointData exit;

    public InfectedMap(ServerLevel level, String name, AreaData area) {
        super(level, name, area, InfectedMod.TYPE);
        id = RoomId.of(gameType(), name);
        for (Side side : Side.values()) {
            var team = addTeam(side.id, CAPACITY).getPlayerTeam();
            if (com.cdp.codpattern.app.match.management.MapMutationResources.borrowingScoreboardTeams()) continue;
            team.setColor(side == INFECTED ? ChatFormatting.RED : ChatFormatting.AQUA);
            team.setAllowFriendlyFire(false);
            team.setNameTagVisibility(Team.Visibility.HIDE_FOR_OTHER_TEAMS);
        }
        match = new InfectedMatch(this);
        roster = new InfectedRoster(this);
        var lifecycle = new ModeRoomLifecyclePort() {
            @Override public JoinRoomResult checkTransferAdmission(ServerPlayer player, JoinRoomRequest request) {
                return checkAdmission(player, request);
            }
            @Override public JoinRoomResult join(ServerPlayer player, JoinRoomRequest request) {
                return InfectedMap.this.join(player, request);
            }
            @Override public LeaveRoomResult leave(ServerPlayer player) { return leaveRoom(player); }
            @Override public void syncToClient() { InfectedMap.this.syncToClient(); }
            @Override public ModeForceEndHandler forceEndHandler() { return InfectedMap.this; }
            @Override public RoomId roomId() { return id; }
            @Override public String gameType() { return getGameType(); }
            @Override public String mapName() { return getMapName(); }
            @Override public String modeDisplayNameKey() { return InfectedMod.NAME; }
        };
        handle = ModeRoomHandle.builder(id, this, lifecycle).withRoster(roster).withReady(match).withVote(match.vote)
                .withTick(match).withCombatEvents(match).withRespawnPolicy(match).withKitDistribution(match)
                .withRuntimeState(match).withMapEdit(new InfectedMapEditor(this)).build();
    }

    BaseTeam team(Side side) { return getMapTeams().getTeamByName(side.id).orElseThrow(); }

    boolean hasSafeSpawn(Side side, ServerPlayer player) {
        return team(side).getSpawnPointsData().stream().anyMatch(point -> safeSpawn(point, player));
    }

    private boolean safeSpawn(SpawnPointData point, ServerPlayer player) {
        var feet = point.getPosition();
        var bounds = getMapArea().getBlockInclusiveAABB();
        return point.getDimension().equals(getServerLevel().dimension())
                && bounds.contains(feet.getCenter()) && bounds.contains(feet.above().getCenter())
                // Start checks use the original player-specific collision probe, even on a remote map.
                // Management summaries have no player and must never load remote chunks.
                && (player == null || SpawnSafetyValidator.isSafe(getServerLevel(), player, point))
                && DeploymentPicking.standing(getServerLevel(), feet, null).isEmpty();
    }

    @Override public boolean teleportToPoint(ServerPlayer player, SpawnPointData data) {
        // Reject unsafe assignments and let the host retry other points. Spectators use the host's own center.
        return (containsSpectator(player) || safeSpawn(data, player)) && super.teleportToPoint(player, data);
    }

    Side side(ServerPlayer player) {
        return findTeamNameByPlayer(player).map(id -> INFECTED.id.equals(id) ? INFECTED : SURVIVORS).orElse(null);
    }

    void infect(ServerPlayer player) { getMapTeams().joinTeam(INFECTED.id, player); }
    void resetAffiliation(ServerPlayer player) {
        if (side(player) == INFECTED) getMapTeams().joinTeam(SURVIVORS.id, player);
    }
    void markStarted(boolean started) { isStart = started; }

    RoomTerminationService termination() { return RoomTerminationService.get(getServerLevel().getServer()); }

    List<ServerPlayer> onlineRoster() {
        var playerList = getServerLevel().getServer().getPlayerList();
        return getMapTeams().getJoinedUUID().stream().map(playerList::getPlayer).filter(Objects::nonNull).toList();
    }

    void publish() {
        CodTdmRoomManager.getInstance().markRoomListDirty();
        syncToClient();
        match.members().forEach(this::syncRuntimeState);
    }

    void syncRuntimeState(ServerPlayer player) {
        ModNetworkChannel.sendToPlayer(new ModeRuntimeStatePacket(match.runtimeStateSnapshot(player)), player);
    }

    @Override public void join(ServerPlayer player) { join(player, JoinRoomRequest.autoTeam()); }
    @Override public void join(String desiredTeam, ServerPlayer player) { join(player); }
    @Override public void joinSpec(ServerPlayer player) { join(player, JoinRoomRequest.spectatorOnly()); }

    private JoinRoomResult checkAdmission(ServerPlayer player, JoinRoomRequest request) {
        if (player == null) return JoinRoomResult.failure(id, "PLAYER_MISSING", "");
        if (containsJoinedPlayer(player.getUUID())) return JoinRoomResult.success(id, "ALREADY_JOINED");
        if (request != null && request.spectator()) return JoinRoomResult.failure(id, "SPECTATOR_UNSUPPORTED", "");
        if (!isJoinable() || !termination().canJoin(id, player.getUUID()) || !ServerMapStorage.canUse(gameType()))
            return JoinRoomResult.failure(id, "PHASE_LOCKED", "");
        return JoinRoomResult.success(id, "OK");
    }

    public JoinRoomResult join(ServerPlayer player, JoinRoomRequest request) {
        JoinRoomResult admission = checkAdmission(player, request);
        if (!admission.success() || "ALREADY_JOINED".equals(admission.code())) return admission;
        if (FPSMCore.isMemberOfOtherRoom(player, id))
            return JoinRoomResult.failure(id, "ALREADY_IN_OTHER_ROOM", "");
        var level = player.serverLevel();
        var here = new SpawnPointData(level.dimension(), player.blockPosition(), player.getYRot(), player.getXRot());
        if (!termination().transferring(player.getUUID()) && (!SpawnSafetyValidator.isSafe(level, player, here)
                || !level.noCollision(player, player.getBoundingBox()) || !player.onGround())) {
            var reason = Component.translatable("message.cdp_infected.safe_entry");
            player.sendSystemMessage(reason);
            return JoinRoomResult.failure(id, "UNSAFE_RETURN_POSITION", reason.getString());
        }
        super.join(SURVIVORS.id, player);
        if (!containsJoinedPlayer(player.getUUID())) return JoinRoomResult.failure(id, "PHASE_LOCKED", "");
        match.initializeReadyState(player);
        publish();
        return admission;
    }

    @Override public void leave(ServerPlayer player) { leaveRoom(player); }

    private LeaveRoomResult leaveRoom(ServerPlayer player) {
        if (player == null || !containsJoinedPlayer(player.getUUID())) return LeaveRoomResult.failure(id, "NOT_IN_ROOM", "");
        try {
            match.closeUse(player);
            super.leave(player);
            ModNetworkChannel.sendToPlayer(new GamePhasePacket("WAITING", 0), player);
            match.remove(player.getUUID());
            publish();
            if (getMapTeams().getJoinedPlayersWithSpec().isEmpty()) resetGame();
            return LeaveRoomResult.success(id, "OK");
        } catch (IllegalStateException failure) {
            LogUtils.getLogger().warn("Could not recover player {} from {}", player.getUUID(), id.encode(), failure);
            return LeaveRoomResult.failure(id, "RECOVERY_PENDING", "");
        }
    }

    @Override public void onPlayerLoggedOut(ServerPlayer player) { leave(player); }
    @Override public Set<UUID> deletionMembers() { return Set.copyOf(getMapTeams().getJoinedPlayersWithSpec()); }
    @Override public void evictRecoveredMember(UUID player) {
        if (!getMapTeams().removePlayer(player)) return;
        match.remove(player);
        publish();
    }

    @Override public ModeForceEndHandler forceEndHandler() { return this; }
    @Override public ModeOperationResult<Void> stop(ForceEndContext context) {
        markStarted(false);
        match.stop();
        return ModeOperationResult.success(null);
    }
    @Override public ModeOperationResult<Void> cleanup(ForceEndContext context) {
        CodTdmRoomManager.getInstance().markRoomListDirty();
        return ModeOperationResult.success(null);
    }

    @Override public void startGame() { match.vote.startApprovedMatch(); }
    @Override public void resetGame() { termination().finishNormally(this); }
    @Override public boolean victoryGoal() { return false; }
    @Override public void victory() {}
    @Override public void syncToClient() { roster.sync(); }
    @Override public InfectedMap getMap() { return this; }
    @Override public ModeRoomHandle roomHandle() { return handle; }
    @Override public RoomId roomId() { return id; }
    @Override public String getGameType() { return InfectedMod.TYPE; }
    @Override public String gameType() { return getGameType(); }
    @Override public String mapName() { return getMapName(); }
    @Override public String modeDisplayNameKey() { return InfectedMod.NAME; }
    @Override public List<TeamDescriptor> teamDescriptors() { return InfectedMod.TEAMS; }
    @Override public AreaData mapArea() { return getMapArea(); }
    @Override public String dimensionId() { return getServerLevel().dimension().location().toString(); }
    @Override public String phaseName() { return match.phase().name(); }
    @Override public boolean isWaitingPhase() { return match.waiting(); }
    @Override public boolean isStarted() { return !match.waiting(); }
    @Override public boolean isPlayingPhase() { return match.phase() == InfectedMatch.Phase.PLAYING; }
    @Override public boolean canDealDamage() { return isPlayingPhase(); }
    @Override public boolean isPlayerInvincible(UUID player) { return !match.canFight(player); }
    @Override public int getRemainingTimeTicks() { return match.remaining(); }
    @Override public boolean containsJoinedPlayer(UUID player) { return checkGameHasPlayer(player); }
    @Override public boolean containsSpectator(ServerPlayer player) { return checkSpecHasPlayer(player); }
    @Override public int getMaxPlayerCapacity() { return CAPACITY; }
    @Override public boolean hasTeam(String name) { return getMapTeams().checkTeam(name); }
    @Override public boolean isTeamFull(String name) { return getMapTeams().testTeamIsFull(name); }
    @Override public boolean isJoinable() { return isWaitingPhase() && !recoveryBlocked() && playerCount() < CAPACITY; }
    @Override public Optional<String> findTeamNameByPlayer(ServerPlayer player) {
        return getMapTeams().getTeamByPlayer(player).map(team -> team.name);
    }
    @Override public Optional<String> chooseAutoJoinTeam(int ignored) { return isJoinable() ? Optional.of(SURVIVORS.id) : Optional.empty(); }
    @Override public boolean canJoinWithBalance(String name, int ignored) { return SURVIVORS.id.equals(name) && isJoinable(); }
    @Override public Map<String, Integer> getTeamPlayerCountsSnapshot() {
        return Map.of(INFECTED.id, team(INFECTED).getPlayerCount(), SURVIVORS.id, team(SURVIVORS).getPlayerCount());
    }
    @Override public Map<String, Integer> getTeamScoresSnapshot() { return getTeamPlayerCountsSnapshot(); }
    @Override public Optional<SpawnPointData> matchEndTeleportPoint() { return Optional.ofNullable(exit); }
    @Override public boolean hasMatchEndTeleportPoint() { return exit != null; }
    @Override public void setMatchEndTeleportPoint(SpawnPointData point) { exit = point; }
}
