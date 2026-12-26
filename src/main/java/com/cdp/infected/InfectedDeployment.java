package com.cdp.infected;

import com.cdp.codpattern.app.match.extension.ModeHeldToolPreviewContributor;
import com.cdp.codpattern.app.match.management.MapNameValidation;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.deployment.DeploymentPicking;
import com.cdp.codpattern.compat.fpsmatch.map.FpsMatchMapRegistry;
import com.mojang.logging.LogUtils;
import com.phasetranscrystal.fpsmatch.FPSMatch;
import com.phasetranscrystal.fpsmatch.common.item.FPSMCreativeModeTabRegister;
import com.phasetranscrystal.fpsmatch.common.item.tool.*;
import com.phasetranscrystal.fpsmatch.common.packet.AddAreaDataS2CPacket;
import com.phasetranscrystal.fpsmatch.common.packet.AddPointDataS2CPacket;
import com.phasetranscrystal.fpsmatch.common.packet.RemoveDebugDataByPrefixS2CPacket;
import com.phasetranscrystal.fpsmatch.common.service.MapCreationService;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.map.SpawnSafetyValidator;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.RegistryObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.WeakHashMap;

import static com.cdp.infected.InfectedMod.TYPE;
import static com.cdp.infected.InfectedStorage.MapData;

public final class InfectedDeployment extends CreatorToolItem implements WorldToolItem {
    public static final RegistryObject<InfectedDeployment> ITEM =
            InfectedGear.ITEMS.register("deployment_tool", InfectedDeployment::new);
    private static final WeakHashMap<ServerPlayer, Draft> drafts = new WeakHashMap<>();

    private InfectedDeployment() { super(new Item.Properties().stacksTo(1)); }

    static void register(IEventBus bus) {
        bus.addListener(InfectedDeployment::addCreativeItem);
        InfectedDeployNetwork.register();
    }

    private static void addCreativeItem(BuildCreativeModeTabContentsEvent event) {
        if (FPSMCreativeModeTabRegister.CODPATTERN_TOOLS_AND_ITEMS_KEY.equals(event.getTabKey())) event.accept(ITEM);
    }

    public enum Layer {
        BOUNDS("bounds"), SURVIVORS("survivors"), INFECTED("infected");
        private final String key;
        Layer(String key) { this.key = key; }
        public Component label() { return text(key); }
    }

    public enum Action {
        NEW, PREVIOUS_MAP, NEXT_MAP, BOUNDS, SURVIVORS, INFECTED, SAVE, REFRESH, PREVIOUS_POINT, NEXT_POINT, REMOVE, NAME
    }

    public static Component text(String key, Object... args) {
        return Component.translatable("deploy.cdp_infected." + key, args);
    }

    interface Bridge {
        Component submit(ServerPlayer player, Draft draft, int index, SpawnPointData addition);
    }
    static Bridge bridge;

    static final class Draft {
        String revision;
        DeploymentPicking.Hit first, second;
        UUID pending;
        int expires;
        final net.minecraft.nbt.CompoundTag tag;
        final ItemStack tool;
        final ResourceKey<Level> dimension;
        UUID session = UUID.randomUUID();
        InfectedMap map;
        MapData saved;
        Layer layer = Layer.BOUNDS;
        BlockPos a, b;
        int point;
        String name = "";
        Component status = Component.empty();

        Draft(ServerPlayer player) {
            tool = player.getMainHandItem();
            tag = tool.getTag() == null ? null : tool.getTag().copy();
            dimension = player.level().dimension();
        }

        void select(InfectedMap next) {
            revision = next == null ? "" : MapManagementService.revision(next.getServerLevel().getServer(), next.roomId());
            first = second = null;
            map = next;
            saved = next == null ? null : InfectedStorage.INSTANCE.capturePayload(next);
            layer = Layer.BOUNDS;
            a = b = null;
            point = 0;
            name = "";
        }
    }

    private static boolean allowed(ServerPlayer player) {
        return player.isAlive() && player.connection != null && player.connection.connection.isConnected()
                && ToolAccessHelper.hasAdminAccess(player) && FPSMCore.initialized()
                && FPSMCore.getInstance().getMapByPlayerWithSpec(player).isEmpty();
    }

    static Draft current(ServerPlayer player) {
        if (!allowed(player) || !player.getMainHandItem().is(ITEM.get())) {
            drafts.remove(player);
            return null;
        }
        var draft = drafts.get(player);
        if (draft == null || draft.tool != player.getMainHandItem()
                || !java.util.Objects.equals(draft.tag,draft.tool.getTag()) || !draft.dimension.equals(player.level().dimension())) {
            draft = new Draft(player);
            drafts.put(player, draft);
        }
        if (draft.pending != null && player.server.getTickCount() - draft.expires >= 0) {
            draft.pending = null;
            draft.status = text("stale");
            draft.session = UUID.randomUUID();
        }
        return draft;
    }

    private static InfectedDeployNetwork.View open(Draft draft) {
        draft.session = UUID.randomUUID();
        return view(draft);
    }

    @Override public void handleWorldInteraction(ServerPlayer player, ItemStack stack, ToolInteractionAction action,
                                                 ToolInteractionHit hit) {
        if (stack != player.getMainHandItem()) return;
        var draft = current(player);
        if (draft == null) return;
        if (action == ToolInteractionAction.CTRL_RIGHT_CLICK) {
            InfectedDeployNetwork.show(player, open(draft), true);
            return;
        }
        if (hit == null || action != ToolInteractionAction.LEFT_CLICK_BLOCK && action != ToolInteractionAction.RIGHT_CLICK_BLOCK) return;
        draft.session = UUID.randomUUID();
        draft.status = safely(draft, () -> capture(player, draft, action, hit.clickedBlockPos()));
        player.displayClientMessage(draft.status, true);
    }

    private static Component capture(ServerPlayer player, Draft draft, ToolInteractionAction action, BlockPos clicked) {
        String error = issue(draft);
        if (error != null) return text(error);
        if (!player.serverLevel().hasChunkAt(clicked)
                || player.getEyePosition().distanceToSqr(Vec3.atCenterOf(clicked)) > Math.pow(player.getBlockReach() + 1, 2))
            return text("out_of_reach");
        var hit = DeploymentPicking.trace(player.serverLevel(),player.getEyePosition(),player.getLookAngle());
        if (!hit.valid() || !hit.block().equals(clicked)) return text("out_of_reach");
        if (draft.layer == Layer.BOUNDS) {
            if (!insideWorld(player.serverLevel(), clicked)) return text("invalid_bounds");
            if (action == ToolInteractionAction.LEFT_CLICK_BLOCK) {
                draft.a = clicked.immutable();
                draft.first = hit;
            } else {
                draft.b = clicked.immutable();
                draft.second = hit;
            }
            return text("marked", action == ToolInteractionAction.LEFT_CLICK_BLOCK ? "A" : "B", clicked.toShortString());
        }
        if (action != ToolInteractionAction.LEFT_CLICK_BLOCK) return text("point_help");
        if (draft.map == null) return text("need_map");
        BlockPos feet = clicked.above();
        var spawn = new SpawnPointData(draft.dimension, feet, net.minecraft.util.Mth.wrapDegrees(player.getYRot()), 0);
        if (!draft.saved.areaData().getBlockInclusiveAABB().contains(Vec3.atBottomCenterOf(feet))
                || !draft.saved.areaData().getBlockInclusiveAABB().contains(Vec3.atCenterOf(feet.above())))
            return text("outside");
        var level = player.serverLevel();
        if (!insideWorld(level, feet.above()) || !level.getFluidState(feet).isEmpty()
                || !level.getFluidState(feet.above()).isEmpty()
                || level.getBlockState(clicked).getCollisionShape(level, clicked).isEmpty()
                || !SpawnSafetyValidator.isSafe(level, player, spawn)) return text("unsafe_point");
        var points = new ArrayList<>(points(draft));
        int index = 0;
        while (index < points.size() && !points.get(index).getPosition().equals(feet)) index++;
        if (!DeploymentPicking.standing(level, feet, null).isEmpty()) return text("unsafe_point");
        if (bridge != null) return bridge.submit(player,draft,index,spawn);
        if (index == points.size()) points.add(spawn);
        else points.set(index, spawn);
        savePoints(draft, points, -1);
        draft.point = index;
        return text("point_saved", draft.layer.label(), feet.toShortString());
    }

    static InfectedDeployNetwork.View act(ServerPlayer player, UUID session, Action action, String value) {
        var draft = current(player);
        if (draft == null) return null;
        if (draft.pending != null) return view(draft);
        if (!draft.session.equals(session)) {
            draft.status = text("stale");
            return view(draft);
        }
        draft.session = UUID.randomUUID();
        draft.status = safely(draft, () -> apply(player, draft, action, value));
        return view(draft);
    }

    private static Component apply(ServerPlayer player, Draft draft, Action action, String value) {
        return switch (action) {
            case NAME -> {
                if (draft.map == null) draft.name = value;
                yield draft.status;
            }
            case NEW -> { draft.select(null); yield Component.empty(); }
            case PREVIOUS_MAP, NEXT_MAP -> cycleMap(player.serverLevel(), draft, action == Action.NEXT_MAP ? 1 : -1);
            case REFRESH -> {
                if (draft.map == null) draft.a = draft.b = null;
                else draft.select(find(draft.map.getMapName(), player.serverLevel()));
                yield text("refreshed");
            }
            default -> edit(player, draft, action, value);
        };
    }

    private static Component edit(ServerPlayer player, Draft draft, Action action, String value) {
        String error = issue(draft);
        if (error != null) return text(error);
        if (action == Action.SAVE && draft.layer == Layer.BOUNDS) return saveBounds(player, draft, value);
        if (draft.map == null) return text("need_map");
        return switch (action) {
            case BOUNDS, SURVIVORS, INFECTED -> {
                draft.layer = Layer.valueOf(action.name());
                draft.point = 0;
                yield Component.empty();
            }
            case PREVIOUS_POINT, NEXT_POINT -> {
                int size = points(draft).size();
                if (size > 0) draft.point = Math.floorMod(draft.point + (action == Action.NEXT_POINT ? 1 : -1), size);
                yield Component.empty();
            }
            case REMOVE -> {
                var points = new ArrayList<>(points(draft));
                if (draft.point >= points.size()) yield text("no_points");
                if (bridge != null) yield bridge.submit(player,draft,draft.point,null);
                points.remove(draft.point);
                savePoints(draft, points, draft.point);
                draft.point = Math.max(0, Math.min(draft.point, points.size() - 1));
                yield text("point_removed");
            }
            default -> text("point_help");
        };
    }

    private static Component saveBounds(ServerPlayer player, Draft draft, String value) {
        if (draft.map == null) draft.name = value;
        if (draft.a == null || draft.b == null || draft.a.equals(draft.b)
                || !insideWorld(player.serverLevel(), draft.a) || !insideWorld(player.serverLevel(), draft.b))
            return text("invalid_bounds");
        var area = new AreaData(draft.a, draft.b);
        if (draft.map == null) {
            var name = MapNameValidation.validate(value);
            if (!name.valid()) return Component.translatable("screen.codpattern.map_admin.result.invalid_name");
            if (bridge != null) {
                draft.name = name.normalized();
                return bridge.submit(player,draft,-1,null);
            }
            var result = MapCreationService.instance().createMap(player, TYPE, name.normalized(), draft.a, draft.b);
            if (result.success()) {
                draft.select((InfectedMap) result.map());
                draft.layer = Layer.SURVIVORS;
            }
            return Component.translatable(result.messageKey(), result.arguments().toArray());
        }
        var old = draft.saved;
        if (!canKeep(area, old.survivorSpawns()) || !canKeep(area, old.infectedSpawns())) return text("excluded_points");
        if (bridge != null) return bridge.submit(player,draft,-1,null);
        commit(draft, new MapData(TYPE, old.mapName(), old.levelName(), area, old.survivorSpawns(),
                old.infectedSpawns(), old.matchEndTeleportPoint()), -1);
        draft.a = draft.b = null;
        return text("bounds_saved");
    }

    private static boolean canKeep(AreaData area, List<SpawnPointData> points) {
        var bounds = area.getBlockInclusiveAABB();
        return points.stream().allMatch(point -> bounds.contains(Vec3.atBottomCenterOf(point.getPosition()))
                && bounds.contains(Vec3.atCenterOf(point.getPosition().above())));
    }

    private static void savePoints(Draft draft, List<SpawnPointData> points, int removed) {
        var old = draft.saved;
        commit(draft, new MapData(TYPE, old.mapName(), old.levelName(), old.areaData(),
                draft.layer == Layer.SURVIVORS ? points : old.survivorSpawns(),
                draft.layer == Layer.INFECTED ? points : old.infectedSpawns(), old.matchEndTeleportPoint()), removed);
    }

    private static void commit(Draft draft, MapData value, int removed) {
        var server = draft.map.getServerLevel().getServer();
        if (!draft.revision.equals(MapManagementService.revision(server,draft.map.roomId())))
            throw new IllegalStateException("Stale legacy tool");
        String field = switch (draft.layer) {
            case SURVIVORS -> InfectedDefinition.SURVIVORS;
            case INFECTED -> InfectedDefinition.INFECTED;
            case BOUNDS -> "";
        };
        draft.map = InfectedStorage.update(draft.map, value, field, removed);
        draft.revision = MapManagementService.revision(server,draft.map.roomId());
        draft.saved = InfectedStorage.INSTANCE.capturePayload(draft.map);
    }

    static void completed(ServerPlayer player, Draft draft, UUID operation, String name,
                          int index, boolean deleting, boolean success, String error) {
        if (drafts.get(player) != draft || !operation.equals(draft.pending)) return;
        draft.pending = null;
        if (current(player) != draft) return;
        Layer layer = draft.layer;
        boolean creating = draft.map == null;
        InfectedMap refreshed = success ? find(name,player.serverLevel()) : null;
        if (refreshed != null) {
            draft.select(refreshed);
            draft.layer = creating ? Layer.SURVIVORS : layer;
            draft.point = Math.max(0,Math.min(index,points(draft).size()-1));
            draft.status = index < 0 ? text("bounds_saved") : deleting ? text("point_removed")
                    : text("point_saved",layer.label(), points(draft).get(draft.point).getPosition().toShortString());
        } else draft.status = text("stale".equals(error) ? "stale" : "save_failed");
        draft.session = UUID.randomUUID();
        InfectedDeployNetwork.show(player,view(draft),false);
        player.displayClientMessage(draft.status,true);
    }

    private static List<SpawnPointData> points(Draft draft) {
        return draft.saved == null ? List.of() : switch (draft.layer) {
            case BOUNDS -> List.of();
            case SURVIVORS -> draft.saved.survivorSpawns();
            case INFECTED -> draft.saved.infectedSpawns();
        };
    }

    private static InfectedMap find(String name, ServerLevel level) {
        if (name.isEmpty()) return null;
        var map = FpsMatchMapRegistry.findByName(TYPE, name).orElse(null);
        return map instanceof InfectedMap infected && infected.getServerLevel() == level ? infected : null;
    }

    private static Component cycleMap(ServerLevel level, Draft draft, int direction) {
        var maps = FpsMatchMapRegistry.listMaps(TYPE).stream().filter(map -> map.getServerLevel() == level)
                .map(InfectedMap.class::cast).sorted(Comparator.comparing(InfectedMap::getMapName)).toList();
        if (maps.isEmpty()) return text("no_maps");
        if (draft.a != null || draft.b != null) return text("pending");
        int index = maps.indexOf(draft.map);
        draft.select(maps.get(index < 0 ? (direction < 0 ? maps.size() - 1 : 0)
                : Math.floorMod(index + direction, maps.size())));
        return Component.empty();
    }

    private static boolean insideWorld(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos);
    }

    private static String issue(Draft draft) {
        if (draft.pending != null) return "waiting";
        if (draft.map == null) return null;
        if (!InfectedStorage.editable(draft.map)) return "locked";
        return draft.saved.equals(InfectedStorage.INSTANCE.capturePayload(draft.map)) ? null : "stale";
    }

    private static Component safely(Draft draft, java.util.function.Supplier<Component> operation) {
        try {
            return operation.get();
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Infected deployment failed for {}", draft.map == null ? draft.name : draft.map.getMapName(), failure);
            return text("save_failed");
        }
    }

    private static InfectedDeployNetwork.View view(Draft draft) {
        var data = draft.saved;
        var points = points(draft);
        String error = issue(draft);
        return new InfectedDeployNetwork.View(draft.session, draft.layer, data == null ? "" : data.mapName(), draft.name,
                draft.a, draft.b, data == null ? null : data.areaData().pos1(), data == null ? null : data.areaData().pos2(),
                data == null ? 0 : data.survivorSpawns().size(), data == null ? 0 : data.infectedSpawns().size(),
                draft.point, draft.point >= points.size() ? null : points.get(draft.point).getPosition(),
                error == null, error == null ? draft.status : text(error));
    }

    @Override public void appendHoverText(ItemStack stack, Level level, List<Component> lines, TooltipFlag flag) {
        lines.add(text("tool_hint"));
    }

    enum Preview implements ModeHeldToolPreviewContributor {
        INSTANCE;

        private record State(MapData data, Layer layer, BlockPos a, BlockPos b, int point) {}
        private final WeakHashMap<ServerPlayer, State> visible = new WeakHashMap<>();

        @Override public String id() { return "cdp_infected:deployment"; }
        @Override public boolean matches(ItemStack stack) { return stack != null && stack.is(ITEM.get()); }
        private String prefix(ServerPlayer player) { return "held_tool_preview:cdp_infected:" + player.getUUID() + ":"; }

        @Override public void clear(ServerPlayer player) {
            if (visible.remove(player) != null)
                FPSMatch.sendToPlayer(player, new RemoveDebugDataByPrefixS2CPacket(prefix(player)));
        }

        @Override public void sync(ServerPlayer player, ItemStack stack) {
            var draft = matches(stack) ? current(player) : null;
            if (draft == null || issue(draft) != null) { clear(player); return; }
            var state = new State(draft.saved, draft.layer, draft.a, draft.b, draft.point);
            if (state.equals(visible.get(player))) return;
            clear(player);
            visible.put(player, state);
            String prefix = prefix(player);
            if (state.data() != null) {
                FPSMatch.sendToPlayer(player, new AddAreaDataS2CPacket(prefix + "arena",
                        Component.literal(state.data().mapName()), 0xFFB7B8C7, state.data().areaData()));
                showPoints(player, prefix, Layer.SURVIVORS, state.data().survivorSpawns(), InfectedMod.BLUE, state);
                showPoints(player, prefix, Layer.INFECTED, state.data().infectedSpawns(), InfectedMod.RED, state);
            }
            if (state.a() != null) showPoint(player, prefix + "a", Component.literal("A"), 0xFFFFFFFF, state.a(), Float.NaN);
            if (state.b() != null) showPoint(player, prefix + "b", Component.literal("B"), 0xFFFFFFFF, state.b(), Float.NaN);
            if (state.a() != null && state.b() != null) {
                FPSMatch.sendToPlayer(player, new AddAreaDataS2CPacket(prefix + "draft", Layer.BOUNDS.label(), 0xFFFFFFFF,
                        new AreaData(state.a(), state.b())));
            }
        }

        private void showPoints(ServerPlayer player, String key, Layer side, List<SpawnPointData> points, int color, State state) {
            for (int i = 0; i < points.size(); i++) {
                var point = points.get(i);
                if (point.getDimension().equals(player.level().dimension()))
                    showPoint(player, key + side.name() + i, side.label().copy().append(" " + (i + 1)),
                            state.layer() == side && state.point() == i ? 0xFFFFFFFF : color, point.getPosition(), point.getYaw());
            }
        }

        private void showPoint(ServerPlayer player, String key, Component title, int color, BlockPos pos, float yaw) {
            FPSMatch.sendToPlayer(player, new AddPointDataS2CPacket(key, title, color, Vec3.atCenterOf(pos), yaw));
        }
    }
}
