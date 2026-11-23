package com.electrifiedded.helpfulvillagers.network;

import com.electrifiedded.helpfulvillagers.block.TileBuildMarker;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/** Client -> server: one setting of a builder's marker changed in its screen. Checked and clamped server-side. */
public class MsgBuildField implements IMessage {

    BlockPos pos;
    int field;
    int value;
    String text = "";

    public MsgBuildField() {}

    public MsgBuildField(BlockPos pos, int field, int value, String text) {
        this.pos = pos;
        this.field = field;
        this.value = value;
        this.text = text == null ? "" : text;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        pos = BlockPos.fromLong(buf.readLong());
        field = buf.readByte();
        value = buf.readInt();
        text = ByteBufUtils.readUTF8String(buf);
        if (text.length() > 128) text = text.substring(0, 128);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(pos.toLong());
        buf.writeByte(field);
        buf.writeInt(value);
        ByteBufUtils.writeUTF8String(buf, text);
    }

    public static class Handler implements IMessageHandler<MsgBuildField, IMessage> {
        @Override
        public IMessage onMessage(MsgBuildField msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                if (!player.world.isBlockLoaded(msg.pos) || player.getDistanceSq(msg.pos) > 64) return;
                TileEntity te = player.world.getTileEntity(msg.pos);
                if (te instanceof TileBuildMarker) ((TileBuildMarker) te).applyField(msg.field, msg.value, msg.text, player);
            });
            return null;
        }
    }
}
