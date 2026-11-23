package com.electrifiedded.helpfulvillagers.proxy;

import com.electrifiedded.helpfulvillagers.client.RenderHelpfulVillager;
import com.electrifiedded.helpfulvillagers.client.RenderVillagerBobber;
import com.electrifiedded.helpfulvillagers.client.gui.BarterState;
import com.electrifiedded.helpfulvillagers.client.gui.GuiBarterBuy;
import com.electrifiedded.helpfulvillagers.client.gui.GuiCraftMenu;
import com.electrifiedded.helpfulvillagers.client.gui.GuiCraftStats;
import com.electrifiedded.helpfulvillagers.client.gui.GuiDialog;
import com.electrifiedded.helpfulvillagers.client.gui.GuiNickname;
import com.electrifiedded.helpfulvillagers.client.gui.GuiProfession;
import com.electrifiedded.helpfulvillagers.client.gui.GuiTeach;
import com.electrifiedded.helpfulvillagers.client.gui.GuiVillagerScreen;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.EntityVillagerBobber;
import com.electrifiedded.helpfulvillagers.network.MsgScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fml.client.registry.RenderingRegistry;

public class ClientProxy extends CommonProxy {

    @Override
    public void preInit() {
        RenderingRegistry.registerEntityRenderingHandler(EntityHelpfulVillager.class, RenderHelpfulVillager::new);
        RenderingRegistry.registerEntityRenderingHandler(EntityVillagerBobber.class, RenderVillagerBobber::new);
        net.minecraftforge.fml.client.registry.ClientRegistry.bindTileEntitySpecialRenderer(
                com.electrifiedded.helpfulvillagers.block.TileQuarryMarker.class,
                new com.electrifiedded.helpfulvillagers.client.RenderQuarryMarker());
        net.minecraftforge.fml.client.registry.ClientRegistry.bindTileEntitySpecialRenderer(
                com.electrifiedded.helpfulvillagers.block.TileBuildMarker.class,
                new com.electrifiedded.helpfulvillagers.client.RenderBuildMarker());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this);
    }

    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    public void models(net.minecraftforge.client.event.ModelRegistryEvent e) {
        for (net.minecraft.item.Item item : new net.minecraft.item.Item[]{com.electrifiedded.helpfulvillagers.block.ModBlocks.QUARRY_MARKER_ITEM,
                com.electrifiedded.helpfulvillagers.block.ModBlocks.BUILD_MARKER_ITEM, com.electrifiedded.helpfulvillagers.block.ModBlocks.BLUEPRINT}) {
            net.minecraftforge.client.model.ModelLoader.setCustomModelResourceLocation(item, 0,
                    new net.minecraft.client.renderer.block.model.ModelResourceLocation(item.getRegistryName(), "inventory"));
        }
    }

    @Override
    public void openMarker(net.minecraft.util.math.BlockPos pos) {
        Minecraft.getMinecraft().displayGuiScreen(new com.electrifiedded.helpfulvillagers.client.gui.GuiQuarryMarker(pos));
    }

    @Override
    public void openBuildMarker(net.minecraft.util.math.BlockPos pos, java.util.List<com.electrifiedded.helpfulvillagers.build.BlueprintStore.Info> entries) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen instanceof com.electrifiedded.helpfulvillagers.client.gui.GuiBuildMarker
                && ((com.electrifiedded.helpfulvillagers.client.gui.GuiBuildMarker) mc.currentScreen).pos().equals(pos)) {
            ((com.electrifiedded.helpfulvillagers.client.gui.GuiBuildMarker) mc.currentScreen).setEntries(entries);
        } else {
            mc.displayGuiScreen(new com.electrifiedded.helpfulvillagers.client.gui.GuiBuildMarker(pos, entries));
        }
    }

    @Override
    public com.electrifiedded.archaiclib.structure.Blueprint clientBlueprint(String id) {
        return com.electrifiedded.helpfulvillagers.client.ClientBlueprints.get(id);
    }

    @Override
    public void receiveBlueprint(String id, byte[] data) {
        com.electrifiedded.helpfulvillagers.client.ClientBlueprints.receive(id, data);
    }

    @Override
    public void disposeProjection(com.electrifiedded.helpfulvillagers.block.TileBuildMarker te) {
        com.electrifiedded.helpfulvillagers.client.RenderBuildMarker.dispose(te);
    }

    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    public void disconnected(net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent e) {
        Minecraft.getMinecraft().addScheduledTask(com.electrifiedded.helpfulvillagers.client.ClientBlueprints::clear);
    }

    /** The area an empty blueprint is marking: corner A to corner B (or to the block looked at). */
    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    public void blueprintArea(net.minecraftforge.client.event.RenderWorldLastEvent e) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null) return;
        net.minecraft.item.ItemStack held = mc.player.getHeldItemMainhand();
        if (held.getItem() != com.electrifiedded.helpfulvillagers.block.ModBlocks.BLUEPRINT
                || com.electrifiedded.helpfulvillagers.item.ItemBlueprint.blueprintId(held) != null) return;
        net.minecraft.util.math.BlockPos a = com.electrifiedded.helpfulvillagers.item.ItemBlueprint.corner(held, "A");
        if (a == null) return;
        net.minecraft.util.math.BlockPos b = com.electrifiedded.helpfulvillagers.item.ItemBlueprint.corner(held, "B");
        if (b == null && mc.objectMouseOver != null && mc.objectMouseOver.typeOfHit == net.minecraft.util.math.RayTraceResult.Type.BLOCK) {
            b = mc.objectMouseOver.getBlockPos();
        }
        if (b == null) b = a;
        net.minecraft.entity.Entity cam = mc.getRenderViewEntity();
        if (cam == null) return;
        float pt = e.getPartialTicks();
        double cx = cam.lastTickPosX + (cam.posX - cam.lastTickPosX) * pt;
        double cy = cam.lastTickPosY + (cam.posY - cam.lastTickPosY) * pt;
        double cz = cam.lastTickPosZ + (cam.posZ - cam.lastTickPosZ) * pt;
        net.minecraft.util.math.AxisAlignedBB box = new net.minecraft.util.math.AxisAlignedBB(a).union(new net.minecraft.util.math.AxisAlignedBB(b))
                .offset(-cx, -cy, -cz).grow(0.005);
        net.minecraft.util.math.BlockPos size = com.electrifiedded.helpfulvillagers.item.ItemBlueprint.sizeOf(a, b);
        boolean tooBig = Math.max(size.getX(), Math.max(size.getY(), size.getZ())) > com.electrifiedded.helpfulvillagers.item.ItemBlueprint.MAX_SIZE;
        net.minecraft.client.renderer.GlStateManager.pushMatrix();
        net.minecraft.client.renderer.GlStateManager.disableTexture2D();
        net.minecraft.client.renderer.GlStateManager.disableLighting();
        net.minecraft.client.renderer.GlStateManager.enableBlend();
        net.minecraft.client.renderer.GlStateManager.depthMask(false);
        org.lwjgl.opengl.GL11.glLineWidth(2.0F);
        net.minecraft.client.renderer.GlStateManager.disableDepth();
        net.minecraft.client.renderer.RenderGlobal.drawSelectionBoundingBox(box, tooBig ? 1F : 0.4F, tooBig ? 0.3F : 0.8F, tooBig ? 0.3F : 1F, 0.3F);
        net.minecraft.client.renderer.GlStateManager.enableDepth();
        net.minecraft.client.renderer.RenderGlobal.drawSelectionBoundingBox(box, tooBig ? 1F : 0.4F, tooBig ? 0.3F : 0.8F, tooBig ? 0.3F : 1F, 1F);
        net.minecraft.client.renderer.GlStateManager.depthMask(true);
        net.minecraft.client.renderer.GlStateManager.disableBlend();
        net.minecraft.client.renderer.GlStateManager.enableTexture2D();
        net.minecraft.client.renderer.GlStateManager.popMatrix();
    }

    @Override
    public void scheduleClient(Runnable r) {
        Minecraft.getMinecraft().addScheduledTask(r);
    }

    @Override
    public void handleScreen(int entityId, int screen, NBTTagCompound data) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) return;
        Entity e = mc.world.getEntityByID(entityId);
        if (!(e instanceof EntityHelpfulVillager)) return;
        EntityHelpfulVillager v = (EntityHelpfulVillager) e;
        GuiScreen open = mc.currentScreen;
        switch (screen) {
            case MsgScreen.DIALOG: mc.displayGuiScreen(new GuiDialog(v, data)); break;
            case MsgScreen.PROFESSION: mc.displayGuiScreen(new GuiProfession(v, data)); break;
            case MsgScreen.NICKNAME: mc.displayGuiScreen(new GuiNickname(v, data)); break;
            case MsgScreen.CRAFT_MENU:
                if (open instanceof GuiCraftMenu) ((GuiVillagerScreen) open).refresh(data);
                else mc.displayGuiScreen(new GuiCraftMenu(v, data));
                break;
            case MsgScreen.CRAFT_STATS:
                if (open instanceof GuiCraftStats) ((GuiVillagerScreen) open).refresh(data);
                else mc.displayGuiScreen(new GuiCraftStats(v, data));
                break;
            case MsgScreen.BARTER_BUY: mc.displayGuiScreen(new GuiBarterBuy(v, data)); break;
            case MsgScreen.BARTER_DATA:
                if (open instanceof GuiBarterBuy) ((GuiBarterBuy) open).refresh(data);
                else BarterState.load(data);
                break;
            case MsgScreen.TEACH_RESULT:
                if (open instanceof GuiTeach) ((GuiTeach) open).showResult(data.getString("Key"));
                break;
            default: break;
        }
    }
}
