package com.cdp.infected;

import com.cdp.infected.client.InfectedDeployScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.UUID;

import static com.cdp.infected.InfectedDeployment.Action;
import static com.cdp.infected.InfectedDeployment.Layer;

public final class InfectedDeployNetwork {
    private static final String VERSION = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.fromNamespaceAndPath(InfectedMod.ID, "deployment"),
            () -> VERSION, VERSION::equals, VERSION::equals);

    private InfectedDeployNetwork() {}

    static void register() {
        CHANNEL.messageBuilder(Request.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, b) -> b.writeUUID(m.session()).writeEnum(m.action()).writeUtf(m.value(), 100))
                .decoder(b -> new Request(b.readUUID(), b.readEnum(Action.class), b.readUtf(100)))
                .consumerMainThread((m, ctx) -> {
                    var player = ctx.get().getSender();
                    if (player != null) show(player, InfectedDeployment.act(player, m.session(), m.action(), m.value()), false);
                }).add();
        CHANNEL.messageBuilder(Response.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((m, b) -> { b.writeBoolean(m.open()); b.writeNullable(m.view(), (out, view) -> view.write(out)); })
                .decoder(b -> new Response(b.readBoolean(), b.readNullable(View::read)))
                .consumerMainThread((m, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                        InfectedDeployScreen.receive(m.view(), m.open()))).add();
    }

    public static void send(UUID session, Action action, String value) {
        CHANNEL.sendToServer(new Request(session, action, value));
    }

    static void show(ServerPlayer player, View view, boolean open) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new Response(open, view));
    }

    private record Request(UUID session, Action action, String value) {}
    private record Response(boolean open, View view) {}

    public record View(UUID session, Layer layer, String map, String name, BlockPos a, BlockPos b, BlockPos savedA,
                       BlockPos savedB, int survivors, int infected, int selected, BlockPos point,
                       boolean editable, Component status) {
        void write(FriendlyByteBuf buf) {
            buf.writeUUID(session).writeEnum(layer).writeUtf(map, 100).writeUtf(name, 100);
            for (BlockPos pos : new BlockPos[]{a, b, savedA, savedB, point}) buf.writeNullable(pos, FriendlyByteBuf::writeBlockPos);
            buf.writeVarInt(survivors).writeVarInt(infected).writeVarInt(selected).writeBoolean(editable);
            buf.writeComponent(status);
        }
        static View read(FriendlyByteBuf buf) {
            var session = buf.readUUID();
            var layer = buf.readEnum(Layer.class);
            var map = buf.readUtf(100);
            var name = buf.readUtf(100);
            var a = buf.readNullable(FriendlyByteBuf::readBlockPos);
            var b = buf.readNullable(FriendlyByteBuf::readBlockPos);
            var savedA = buf.readNullable(FriendlyByteBuf::readBlockPos);
            var savedB = buf.readNullable(FriendlyByteBuf::readBlockPos);
            var point = buf.readNullable(FriendlyByteBuf::readBlockPos);
            return new View(session, layer, map, name, a, b, savedA, savedB, buf.readVarInt(),
                    buf.readVarInt(), buf.readVarInt(), point, buf.readBoolean(), buf.readComponent());
        }
    }
}
