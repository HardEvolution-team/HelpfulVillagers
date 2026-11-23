package com.electrifiedded.helpfulvillagers.network;

import com.electrifiedded.helpfulvillagers.block.TileQuarryMarker;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/** Client -> server: one setting of a quarry marker torch changed in its screen. Values are clamped server-side. */
public class MsgMarker implements IMessage {

    BlockPos pos;
    int field;
    int value;

    public MsgMarker() {}

    public MsgMarker(BlockPos pos, int field, int value) {
        this.pos = pos;
        this.field = field;
        this.value = value;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        pos = BlockPos.fromLong(buf.readLong());
        field = buf.readByte();
        value = buf.readInt();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(pos.toLong());
        buf.writeByte(field);
        buf.writeInt(value);
    }

    public static class Handler implements IMessageHandler<MsgMarker, IMessage> {
        @Override
        public IMessage onMessage(MsgMarker msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                if (!player.world.isBlockLoaded(msg.pos) || player.getDistanceSq(msg.pos) > 64) return;
                TileEntity te = player.world.getTileEntity(msg.pos);
                if (te instanceof TileQuarryMarker) ((TileQuarryMarker) te).applyField(msg.field, msg.value);
            });
            return null;
        }
    }
}
