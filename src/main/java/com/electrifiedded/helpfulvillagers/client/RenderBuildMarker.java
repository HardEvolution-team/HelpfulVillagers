package com.electrifiedded.helpfulvillagers.client;

import com.electrifiedded.archaiclib.client.GhostBlockRenderer;
import com.electrifiedded.archaiclib.structure.BlockItems;
import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.block.ModBlocks;
import com.electrifiedded.helpfulvillagers.block.TileBuildMarker;
import com.electrifiedded.helpfulvillagers.client.gui.GuiBuildMarker;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.item.Item;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hologram of a building site: every block still to be placed as a see-through ghost, blocks that have to
 * go as red boxes, the site outline in cyan. For a path: the path cells in green. Shown while the projection is
 * switched on, while the player holds a marker or a blueprint, or while the marker's screen is open.
 */
public class RenderBuildMarker extends TileEntitySpecialRenderer<TileBuildMarker> {

    /** Per-marker client state: the baked hologram and when it was last brought up to date. */
    public static final class State {
        final GhostBlockRenderer ghost = new GhostBlockRenderer();
        final List<AxisAlignedBB> toDig = new ArrayList<>();
        final List<AxisAlignedBB> path = new ArrayList<>();
        long builtAt = Long.MIN_VALUE;
        int version = -1;
        String key = "";
        BlockPos origin = BlockPos.ORIGIN;
    }

    @Override
    public void render(TileBuildMarker te, double x, double y, double z, float partialTicks, int destroyStage, float alpha) {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.player;
        if (p == null || te.getWorld() == null) return;
        Item marker = ModBlocks.BUILD_MARKER_ITEM;
        boolean holding = p.getHeldItemMainhand().getItem() == marker || p.getHeldItemOffhand().getItem() == marker
                || p.getHeldItemMainhand().getItem() == ModBlocks.BLUEPRINT;
        boolean open = mc.currentScreen instanceof GuiBuildMarker && ((GuiBuildMarker) mc.currentScreen).pos().equals(te.getPos());
        if (!open && !holding && (!te.projection || te.finished)) return;

        State st = te.projectionState instanceof State ? (State) te.projectionState : null;
        if (st == null) {
            st = new State();
            te.projectionState = st;
        }
        World world = te.getWorld();
        BlockPos o = te.getPos();
        double ox = x - o.getX(), oy = y - o.getY(), oz = z - o.getZ();
        long now = world.getTotalWorldTime();

        if (te.isPathMode()) {
            String key = "path" + te.pathLength + te.pathWidth + te.side + te.up + te.facing();
            if (!key.equals(st.key) || now - st.builtAt >= 20 || st.version != te.clientVersion) {
                st.key = key;
                st.builtAt = now;
                st.version = te.clientVersion;
                st.path.clear();
                for (BlockPos c : te.pathColumns()) {
                    BlockPos top = te.pathSurface(c);
                    if (top != null) st.path.add(new AxisAlignedBB(top.getX(), top.getY() + 0.98, top.getZ(), top.getX() + 1, top.getY() + 1.02, top.getZ() + 1));
                }
            }
            begin();
            for (AxisAlignedBB bb : st.path) RenderGlobal.drawSelectionBoundingBox(bb.offset(ox, oy, oz).grow(-0.05, 0, -0.05), 0.4F, 1.0F, 0.4F, 0.9F);
            end();
            return;
        }

        Blueprint.Placement pl = te.placement();
        AxisAlignedBB bounds = pl == null ? null : pl.bounds();
        if (pl != null) {
            String key = pl.min + "|" + pl.rotation + pl.mirror + System.identityHashCode(pl.blueprint);
            if (!key.equals(st.key) || now - st.builtAt >= 20 || st.version != te.clientVersion) {
                st.key = key;
                st.builtAt = now;
                st.version = te.clientVersion;
                rebuild(st, te, pl, world);
            }
            st.ghost.render(ox + st.origin.getX(), oy + st.origin.getY(), oz + st.origin.getZ(), 0.45F);
        }
        begin();
        if (bounds != null) {
            AxisAlignedBB b = bounds.offset(ox, oy, oz).grow(0.003);
            GlStateManager.disableDepth();
            RenderGlobal.drawSelectionBoundingBox(b, 0.3F, 0.9F, 1.0F, 0.25F);
            GlStateManager.enableDepth();
            RenderGlobal.drawSelectionBoundingBox(b, 0.3F, 0.9F, 1.0F, 0.9F);
            int g = pl.groundY();
            AxisAlignedBB ground = new AxisAlignedBB(bounds.minX, g, bounds.minZ, bounds.maxX, g, bounds.maxZ).offset(ox, oy, oz);
            RenderGlobal.drawSelectionBoundingBox(ground, 0.3F, 1.0F, 0.3F, 0.6F);
        }
        for (AxisAlignedBB bb : st.toDig) RenderGlobal.drawSelectionBoundingBox(bb.offset(ox, oy, oz), 1.0F, 0.25F, 0.2F, 0.8F);
        end();
    }

    private static void rebuild(State st, TileBuildMarker te, Blueprint.Placement pl, World world) {
        Map<BlockPos, IBlockState> todo = new LinkedHashMap<>();
        st.toDig.clear();
        int groundY = pl.groundY();
        for (Map.Entry<BlockPos, IBlockState> e : te.wantedMap().entrySet()) {
            BlockPos w = e.getKey();
            IBlockState want = e.getValue();
            if (BlockItems.isUnbuildable(want) || BlockItems.isFarmCrop(want)) continue;
            IBlockState cur = world.getBlockState(w);
            if (te.built(w, cur, want)) continue;
            if (BlockItems.isAir(want)) {
                if (!BlockItems.isAir(cur) && !BlockItems.isLiquid(cur) && st.toDig.size() < 400 && !te.isScaffold(w)) {
                    st.toDig.add(new AxisAlignedBB(w).grow(-0.08));
                }
                continue;
            }
            if (w.getY() < groundY && BlockItems.acceptsGroundInstead(want) && BlockItems.isNaturalGround(cur)) continue;
            // flowing water is shown as the source it comes from
            if (BlockItems.isLiquid(want) && BlockItems.phase(want) == BlockItems.Phase.NONE) continue;
            todo.put(w, want);
            if (!BlockItems.isAir(cur) && !BlockItems.isLiquid(cur) && !cur.getBlock().isReplaceable(world, w)
                    && !TileBuildMarker.isConvertible(want, cur) && st.toDig.size() < 400) {
                st.toDig.add(new AxisAlignedBB(w).grow(-0.08));
            }
        }
        st.origin = pl.min;
        st.ghost.rebuild(todo, pl.min);
    }

    private static void begin() {
        GlStateManager.pushMatrix();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.depthMask(false);
        GL11.glLineWidth(2.0F);
    }

    private static void end() {
        GlStateManager.depthMask(true);
        GlStateManager.disableBlend();
        GlStateManager.enableLighting();
        GlStateManager.enableTexture2D();
        GlStateManager.popMatrix();
    }

    public static void dispose(TileBuildMarker te) {
        if (te.projectionState instanceof State) ((State) te.projectionState).ghost.dispose();
        te.projectionState = null;
    }

    @Override
    public boolean isGlobalRenderer(TileBuildMarker te) {
        return true;
    }
}
