package com.electrifiedded.helpfulvillagers.client;

import com.electrifiedded.helpfulvillagers.block.ModBlocks;
import com.electrifiedded.helpfulvillagers.block.TileQuarryMarker;
import com.electrifiedded.helpfulvillagers.client.gui.GuiQuarryMarker;
import com.electrifiedded.helpfulvillagers.quarry.QuarryArea;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.item.Item;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.opengl.GL11;

/**
 * Outline of the quarry: the whole pit (cyan), the layer being dug (yellow) and the top of the staircase
 * (green). Shown when the border toggle is on, while the player holds a marker torch, or while its screen is open.
 * Drawn once faintly through terrain and once normally, so the area is visible even underground.
 */
public class RenderQuarryMarker extends TileEntitySpecialRenderer<TileQuarryMarker> {

    @Override
    public void render(TileQuarryMarker te, double x, double y, double z, float partialTicks, int destroyStage, float alpha) {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.player;
        if (p == null) return;
        Item marker = ModBlocks.QUARRY_MARKER_ITEM;
        boolean holding = p.getHeldItemMainhand().getItem() == marker || p.getHeldItemOffhand().getItem() == marker;
        boolean open = mc.currentScreen instanceof GuiQuarryMarker;
        if (!te.showBorder && !holding && !open) return;
        if (te.finished && !holding && !open) return;
        QuarryArea a = te.area();
        BlockPos o = te.getPos();
        double ox = x - o.getX(), oy = y - o.getY(), oz = z - o.getZ();
        AxisAlignedBB box = a.bounds().offset(ox, oy, oz).grow(0.002);
        int layer = te.currentLayer();
        AxisAlignedBB cur = new AxisAlignedBB(box.minX, layer + oy, box.minZ, box.maxX, layer + 1 + oy, box.maxZ).grow(0.004);
        BlockPos e = a.entry();
        AxisAlignedBB entry = new AxisAlignedBB(e.down()).offset(ox, oy, oz).grow(0.01);

        GlStateManager.pushMatrix();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.depthMask(false);
        GL11.glLineWidth(2.0F);
        // faint pass through blocks
        GlStateManager.disableDepth();
        RenderGlobal.drawSelectionBoundingBox(box, 0.3F, 0.9F, 1.0F, 0.25F);
        if (!te.finished) RenderGlobal.drawSelectionBoundingBox(cur, 1.0F, 0.9F, 0.2F, 0.25F);
        GlStateManager.enableDepth();
        // solid pass
        RenderGlobal.drawSelectionBoundingBox(box, 0.3F, 0.9F, 1.0F, 0.9F);
        if (!te.finished) RenderGlobal.drawSelectionBoundingBox(cur, 1.0F, 0.9F, 0.2F, 0.9F);
        RenderGlobal.drawSelectionBoundingBox(entry, 0.3F, 1.0F, 0.3F, 0.9F);
        GlStateManager.depthMask(true);
        GlStateManager.disableBlend();
        GlStateManager.enableLighting();
        GlStateManager.enableTexture2D();
        GlStateManager.popMatrix();
    }

    @Override
    public boolean isGlobalRenderer(TileQuarryMarker te) {
        return true;
    }
}
