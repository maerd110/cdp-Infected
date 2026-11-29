package com.cdp.infected;

import com.cdp.codpattern.adapter.forge.network.ModNetworkChannel;
import com.cdp.codpattern.app.match.port.ModeRosterPort;
import com.cdp.codpattern.app.match.runtime.roster.RoomRosterSyncCoordinator;
import com.cdp.codpattern.fpsmatch.room.PlayerInfo;
import com.cdp.codpattern.network.match.RoomPlayerDeltaPacket;
import com.cdp.codpattern.network.match.RoomPreviewRosterPacket;
import com.cdp.codpattern.network.match.RoomRosterDelta;
import com.cdp.codpattern.network.match.TeamPlayerListPacket;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class InfectedRoster implements ModeRosterPort, RoomRosterSyncCoordinator.Source<ServerPlayer>,
        RoomRosterSyncCoordinator.Publisher<ServerPlayer> {
    private final InfectedMap map;
    private final RoomRosterSyncCoordinator<ServerPlayer> sync;

    InfectedRoster(InfectedMap map) {
        this.map = map;
        sync = new RoomRosterSyncCoordinator<>(this, this,
                RoomRosterSyncCoordinator.Settings.deltaEnabled(500, 2000), System::currentTimeMillis);
    }

    void sync() { sync.synchronize(true); }
    @Override public void requestRosterResync(ServerPlayer player) { sync.requestResync(player); }
    @Override public void requestRosterPreview(ServerPlayer player) { sync.requestPreview(player); }
    @Override public String roomKey() { return map.roomId().encode(); }
    @Override public UUID recipientId(ServerPlayer player) { return player.getUUID(); }
    @Override public boolean canRequestResync(ServerPlayer player) { return map.checkGameHasPlayer(player); }
    @Override public Collection<ServerPlayer> liveRecipients() { return map.onlineRoster(); }

    @Override public Map<String, List<PlayerInfo>> rosterSnapshot() {
        var result = new LinkedHashMap<String, List<PlayerInfo>>();
        var players = map.onlineRoster();
        for (var side : InfectedRules.Side.values()) {
            result.put(side.id, players.stream().filter(p -> map.side(p) == side)
                    .sorted(Comparator.comparing(ServerPlayer::getScoreboardName, String.CASE_INSENSITIVE_ORDER)
                            .thenComparing(ServerPlayer::getUUID))
                    .map(map.match::playerInfo).toList());
        }
        return result;
    }

    @Override public void publishFull(String room, int version, Map<String, List<PlayerInfo>> snapshot,
                                      Collection<ServerPlayer> recipients) {
        var packet = new TeamPlayerListPacket(room, version, snapshot);
        recipients.forEach(player -> ModNetworkChannel.sendToPlayer(packet, player));
    }

    @Override public void publishDelta(String room, int version, List<RoomRosterDelta> updates,
                                       Collection<ServerPlayer> recipients) {
        var packet = new RoomPlayerDeltaPacket(room, version, updates);
        recipients.forEach(player -> ModNetworkChannel.sendToPlayer(packet, player));
    }

    @Override public void publishPreview(String room, int version, Map<String, List<PlayerInfo>> snapshot, ServerPlayer player) {
        ModNetworkChannel.sendToPlayer(new RoomPreviewRosterPacket(room, version, snapshot), player);
    }
}
