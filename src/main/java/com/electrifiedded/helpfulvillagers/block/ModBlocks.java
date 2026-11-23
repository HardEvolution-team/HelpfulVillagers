package com.electrifiedded.helpfulvillagers.block;

import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.registry.GameRegistry;

@Mod.EventBusSubscriber(modid = HelpfulVillagers.MODID)
public final class ModBlocks {

    public static BlockQuarryMarker QUARRY_MARKER;
    public static Item QUARRY_MARKER_ITEM;
    public static BlockBuildMarker BUILD_MARKER;
    public static Item BUILD_MARKER_ITEM;
    public static com.electrifiedded.helpfulvillagers.item.ItemBlueprint BLUEPRINT;

    private ModBlocks() {}

    @SubscribeEvent
    public static void blocks(RegistryEvent.Register<Block> e) {
        QUARRY_MARKER = new BlockQuarryMarker();
        e.getRegistry().register(QUARRY_MARKER);
        GameRegistry.registerTileEntity(TileQuarryMarker.class, new ResourceLocation(HelpfulVillagers.MODID, "quarry_marker"));
        BUILD_MARKER = new BlockBuildMarker();
        e.getRegistry().register(BUILD_MARKER);
        GameRegistry.registerTileEntity(TileBuildMarker.class, new ResourceLocation(HelpfulVillagers.MODID, "builder_marker"));
    }

    @SubscribeEvent
    public static void items(RegistryEvent.Register<Item> e) {
        QUARRY_MARKER_ITEM = new ItemBlock(QUARRY_MARKER).setRegistryName(QUARRY_MARKER.getRegistryName());
        e.getRegistry().register(QUARRY_MARKER_ITEM);
        BUILD_MARKER_ITEM = new ItemBlock(BUILD_MARKER).setRegistryName(BUILD_MARKER.getRegistryName());
        e.getRegistry().register(BUILD_MARKER_ITEM);
        BLUEPRINT = new com.electrifiedded.helpfulvillagers.item.ItemBlueprint();
        e.getRegistry().register(BLUEPRINT);
    }
}
