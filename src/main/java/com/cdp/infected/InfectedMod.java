package com.cdp.infected;

import com.cdp.codpattern.app.match.GameModeRuntimeProvider;
import com.cdp.codpattern.app.match.ModeModules;
import com.cdp.codpattern.app.match.ModeRoomHandle;
import com.cdp.codpattern.app.match.extension.ModeModule;
import com.cdp.codpattern.app.match.extension.ModeHeldToolPreviewContributor;
import com.cdp.codpattern.app.match.model.*;
import com.cdp.codpattern.compat.fpsmatch.map.FpsMatchMapRegistry;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.map.BaseMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

@Mod(InfectedMod.ID)
public final class InfectedMod implements ModeModule, GameModeRuntimeProvider {
    public static final String ID = "cdp_infected";
    public static final String TYPE = "infected";
    static final String NAME = "mode.cdp_infected.name";
    public static final int RED = 0xFFFF3045;
    public static final int BLUE = 0xFF50AFFF;
    static final List<TeamDescriptor> TEAMS = List.of(
            new TeamDescriptor("infected", "team.cdp_infected.infected", "team.cdp_infected.infected", RED),
            new TeamDescriptor("survivors", "team.cdp_infected.survivors", "team.cdp_infected.survivors", BLUE));

    private static boolean hasExtensions() {
        try {
            ModeModule.class.getMethod("deploymentProviders");
            Class.forName("com.cdp.codpattern.app.match.deployment.api.DeploymentAccess")
                    .getMethod("toolPoint", net.minecraft.server.level.ServerPlayer.class,
                            Class.forName("com.cdp.codpattern.app.match.deployment.api.DeploymentAccess$Handle"),
                            RoomId.class, String.class, String.class, net.minecraft.core.BlockPos.class);
            return true;
        } catch (NoSuchMethodException legacy) { return false; }
        catch (ClassNotFoundException broken) { throw new IllegalStateException("Incomplete deployment API", broken); }
    }

    static final boolean EXTENDED = hasExtensions();

    public InfectedMod() {
        InfectedGear.ITEMS.register(FMLJavaModLoadingContext.get().getModEventBus());
        InfectedDeployment.register(FMLJavaModLoadingContext.get().getModEventBus());
        ModeModules.contribute(this);
        if (EXTENDED) {
            try {
                var module = Class.forName("com.cdp.infected.InfectedProvider").asSubclass(ModeModule.class)
                        .getConstructor().newInstance();
                ModeModules.contribute(module);
                InfectedDeployment.bridge = (InfectedDeployment.Bridge) module;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot load the Infected deployment provider", error);
            }
        }
    }

    @Override public ResourceLocation id() { return ResourceLocation.fromNamespaceAndPath(ID, TYPE); }
    @Override public String gameType() { return TYPE; }
    @Override public List<ModeHeldToolPreviewContributor> heldToolPreviewContributors() {
        return List.of(InfectedDeployment.Preview.INSTANCE);
    }

    @Override
    public List<GameModeDefinition> definitions() {
        return List.of(new GameModeDefinition(TYPE, List.of(), EXTENDED ? NAME : "mode.cdp_infected.lobby",
                "mode.cdp_infected.room", "mode.cdp_infected.create_hint", TEAMS,
                ModeFamily.PVP_TEAM, TeamPolicy.DYNAMIC_TEAMS, JoinPolicy.WAITING_ONLY,
                LifecycleKind.WAITING_START_PLAYING_ENDED, ScoreboardKind.TEAM_SCORE,
                Set.of(ModeCapability.READY_STATE, ModeCapability.START_VOTE, ModeCapability.MATCH_END_TELEPORT,
                        ModeCapability.ROUND_START_SPAWNS, ModeCapability.KILL_FEED),
                Optional.of(this), Optional.of(InfectedStorage.INSTANCE), Optional.of(InfectedMapEditor.SCHEMA),
                Optional.of(new ClientModePresentation("textures/gui/modes/shared_preview.png", 3840, 2160,
                        RED, "mode.cdp_infected.description", ""))));
    }

    @Override public InfectedMap createMap(ServerLevel level, String name, AreaData area) {
        return new InfectedMap(level, name, area);
    }

    @Override public Optional<ModeRoomHandle> roomHandle(BaseMap map) {
        return map instanceof InfectedMap infected ? Optional.of(infected.roomHandle()) : Optional.empty();
    }

    @Override public Stream<ModeRoomHandle> listRoomHandles() {
        return !FPSMCore.initialized() ? Stream.empty()
                : FpsMatchMapRegistry.listMaps(TYPE).stream().flatMap(map -> roomHandle(map).stream());
    }
}
