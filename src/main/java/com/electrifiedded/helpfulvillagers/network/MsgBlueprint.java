package com.electrifiedded.helpfulvillagers.network;

import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.build.BlueprintStore;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Both ways: the client asks for a blueprint by id (no data), the server answers with the compressed template
 * (no data: unknown id). The client needs it for the projection and the size preview.
 */
public class MsgBlueprint implements IMessage {

    String id = "";
    byte[] data = new byte[0];

    public MsgBlueprint() {}

    public MsgBlueprint(String id, byte[] data) {
        this.id = id;
        this.data = data == null ? new byte[0] : data;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        id = ByteBufUtils.readUTF8String(buf);
        int n = buf.readInt();
        if (n < 0 || n > (4 << 20) || n > buf.readableBytes()) n = 0;
        data = new byte[n];
        buf.readBytes(data);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, id);
        buf.writeInt(data.length);
        buf.writeBytes(data);
    }

    public static class ServerHandler implements IMessageHandler<MsgBlueprint, IMessage> {
        @Override
        public IMessage onMessage(MsgBlueprint msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                byte[] out = new byte[0];
                try {
                    Blueprint bp = BlueprintStore.get(player.world, msg.id);
                    if (bp != null) out = bp.toBytes();
                } catch (Exception e) {
                    HelpfulVillagers.LOG.warn("blueprint {} not sent: {}", msg.id, e.toString());
                }
                Net.channel.sendTo(new MsgBlueprint(msg.id, out), player);
            });
            return null;
        }
    }

    public static class ClientHandler implements IMessageHandler<MsgBlueprint, IMessage> {
        @Override
        public IMessage onMessage(MsgBlueprint msg, MessageContext ctx) {
            HelpfulVillagers.proxy.scheduleClient(() -> HelpfulVillagers.proxy.receiveBlueprint(msg.id, msg.data));
            return null;
        }
    }
}
