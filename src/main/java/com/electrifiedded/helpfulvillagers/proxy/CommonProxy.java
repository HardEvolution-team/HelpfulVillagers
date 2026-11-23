package com.electrifiedded.helpfulvillagers.proxy;

import net.minecraft.nbt.NBTTagCompound;

public class CommonProxy {
    public void preInit() {}

    public void init() {}

    public void scheduleClient(Runnable r) {}

    public void handleScreen(int entityId, int screen, NBTTagCompound data) {}

    /** Opens the settings screen of a quarry marker torch (client only). */
    public void openMarker(net.minecraft.util.math.BlockPos pos) {}

    /** Opens (or refreshes) a builder's marker screen (client only). */
    public void openBuildMarker(net.minecraft.util.math.BlockPos pos, java.util.List<com.electrifiedded.helpfulvillagers.build.BlueprintStore.Info> entries) {}

    /** Blueprint known to the client (asks the server for it when missing); null on the server. */
    public com.electrifiedded.archaiclib.structure.Blueprint clientBlueprint(String id) {
        return null;
    }

    public void receiveBlueprint(String id, byte[] data) {}

    /** Frees the projection of a marker that went away (client only). */
    public void disposeProjection(com.electrifiedded.helpfulvillagers.block.TileBuildMarker te) {}
}
