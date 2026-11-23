package com.electrifiedded.helpfulvillagers.network;

import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.build.BlueprintStore;
import io.netty.buffer.ByteBuf;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.ArrayList;
import java.util.List;

/** Server -> client: what a builder's marker can be set to; opens (or refreshes) its screen. */
public class MsgBuildList implements IMessage {

    public BlockPos pos;
    public List<BlueprintStore.Info> entries = new ArrayList<>();

    public MsgBuildList() {}

    public MsgBuildList(BlockPos pos, List<BlueprintStore.Info> entries) {
        this.pos = pos;
        this.entries = entries;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        pos = BlockPos.fromLong(buf.readLong());
        int n = Math.min(buf.readShort(), 512);
        for (int i = 0; i < n; i++) {
            entries.add(new BlueprintStore.Info(ByteBufUtils.readUTF8String(buf), ByteBufUtils.readUTF8String(buf),
                    buf.readUnsignedByte(), buf.readUnsignedByte(), buf.readUnsignedByte()));
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(pos.toLong());
        buf.writeShort(entries.size());
        for (BlueprintStore.Info e : entries) {
            ByteBufUtils.writeUTF8String(buf, e.id);
            ByteBufUtils.writeUTF8String(buf, e.name);
            buf.writeByte(e.sx);
            buf.writeByte(e.sy);
            buf.writeByte(e.sz);
        }
    }

    public static class Handler implements IMessageHandler<MsgBuildList, IMessage> {
        @Override
        public IMessage onMessage(MsgBuildList msg, MessageContext ctx) {
            HelpfulVillagers.proxy.scheduleClient(() -> HelpfulVillagers.proxy.openBuildMarker(msg.pos, msg.entries));
            return null;
        }
    }
}
