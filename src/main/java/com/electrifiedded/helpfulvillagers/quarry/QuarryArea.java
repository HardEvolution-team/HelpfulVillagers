package com.electrifiedded.helpfulvillagers.quarry;

import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;

/**
 * Geometry of a quarry marked by a miner's marker torch. The torch stands just outside one corner; the
 * pit runs {@code length} blocks in the direction the player faced when placing it and {@code width}
 * blocks to the right (or left when mirrored).
 * <p>
 * Local cell (i, j): i = 0..width-1 sideways, j = 0..length-1 forward. The outermost ring of cells
 * carries a one block wide spiral staircase that hugs the pit wall: ring cell k (counted from the corner
 * next to the torch, going forward first) has a stair block at {@code ground - k}, and again every
 * {@code perimeter} blocks lower, so small pits get several laps. Everything else is dug out.
 */
public final class QuarryArea {

    public static final int MIN_SIZE = 3;

    public final BlockPos marker;
    public final EnumFacing forward;
    public final EnumFacing side;
    public final int width;
    public final int length;
    /** the block the torch stands on: top of the stair */
    public final int ground;
    /** highest layer that is cleared (hills above the torch) */
    public final int top;
    /** lowest layer that is dug */
    public final int bottom;
    public final int perimeter;

    public QuarryArea(BlockPos marker, EnumFacing forward, boolean mirror, int width, int length, int above, int bottom) {
        this.marker = marker;
        this.forward = forward.getAxis().isHorizontal() ? forward : EnumFacing.NORTH;
        this.side = mirror ? this.forward.rotateYCCW() : this.forward.rotateY();
        this.width = Math.max(MIN_SIZE, width);
        this.length = Math.max(MIN_SIZE, length);
        this.ground = marker.getY() - 1;
        this.top = ground + Math.max(0, above);
        this.bottom = Math.min(ground, Math.max(1, bottom));
        this.perimeter = 2 * (this.width + this.length) - 4;
    }

    public int x(int i, int j) {
        return marker.getX() + forward.getXOffset() * (j + 1) + side.getXOffset() * (i + 1);
    }

    public int z(int i, int j) {
        return marker.getZ() + forward.getZOffset() * (j + 1) + side.getZOffset() * (i + 1);
    }

    public BlockPos cell(int i, int j, int y) {
        return new BlockPos(x(i, j), y, z(i, j));
    }

    /** Local {i, j} of a world column, or null when outside the pit. */
    public int[] local(int wx, int wz) {
        int dx = wx - marker.getX(), dz = wz - marker.getZ();
        int j = dx * forward.getXOffset() + dz * forward.getZOffset() - 1;
        int i = dx * side.getXOffset() + dz * side.getZOffset() - 1;
        if (i < 0 || j < 0 || i >= width || j >= length) return null;
        return new int[]{i, j};
    }

    public boolean inColumn(BlockPos p) {
        return local(p.getX(), p.getZ()) != null;
    }

    public boolean contains(BlockPos p) {
        return p.getY() >= bottom && p.getY() <= top && inColumn(p);
    }

    /** Index along the wall ring (0 at the corner by the torch), -1 for inner cells. */
    public int ringIndex(int i, int j) {
        int w = width, l = length;
        if (i == 0) return j;
        if (j == l - 1) return l - 1 + i;
        if (i == w - 1) return (l - 1) + (w - 1) + (l - 1 - j);
        if (j == 0) return 2 * (l - 1) + (w - 1) + (w - 1 - i);
        return -1;
    }

    /** Local {i, j} of ring cell k (any k, taken modulo the perimeter). */
    public int[] ringCell(int k) {
        int w = width, l = length;
        k = Math.floorMod(k, perimeter);
        if (k < l) return new int[]{0, k};
        k -= l - 1;
        if (k < w) return new int[]{k, l - 1};
        k -= w - 1;
        if (k < l) return new int[]{w - 1, l - 1 - k};
        k -= l - 1;
        return new int[]{w - 1 - k, 0};
    }

    public boolean isStair(int i, int j, int y) {
        int k = ringIndex(i, j);
        if (k < 0 || y < bottom - 1) return false;
        int d = ground - k - y;
        return d >= 0 && d % perimeter == 0;
    }

    public boolean isStair(BlockPos p) {
        int[] l = local(p.getX(), p.getZ());
        return l != null && isStair(l[0], l[1], p.getY());
    }

    /** Ring index of the stair block at layer y. */
    public int stairIndexAt(int y) {
        return Math.floorMod(ground - y, perimeter);
    }

    /** The stair block lying in layer y. */
    public BlockPos stairAt(int y) {
        int[] c = ringCell(stairIndexAt(y));
        return cell(c[0], c[1], y);
    }

    /** Feet position on top of the staircase: where miners walk in and are put back when they climb out. */
    public BlockPos entry() {
        return cell(0, 0, ground + 1);
    }

    /** Sides of a ring cell that face the pit wall. */
    public EnumFacing[] outward(int i, int j) {
        java.util.List<EnumFacing> out = new java.util.ArrayList<>(2);
        if (i == 0) out.add(side.getOpposite());
        if (i == width - 1) out.add(side);
        if (j == 0) out.add(forward.getOpposite());
        if (j == length - 1) out.add(forward);
        return out.toArray(new EnumFacing[0]);
    }

    /** World box of the pit (block coordinates, max exclusive). */
    public AxisAlignedBB bounds() {
        int x0 = x(0, 0), z0 = z(0, 0), x1 = x(width - 1, length - 1), z1 = z(width - 1, length - 1);
        return new AxisAlignedBB(Math.min(x0, x1), bottom, Math.min(z0, z1), Math.max(x0, x1) + 1, top + 1, Math.max(z0, z1) + 1);
    }

    public int layers() {
        return top - bottom + 1;
    }
}
