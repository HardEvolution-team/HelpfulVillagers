package com.electrifiedded.helpfulvillagers.quarry;

import net.minecraft.util.math.BlockPos;

/** One job in the current layer of a quarry. */
public final class QuarryTask {

    public enum Type {
        /** mine the block (liquids are sealed first) */
        DIG,
        /** the stair block is missing, liquid or would fall: put a filler block there */
        FILL,
        /** light the staircase: wall torch at this (air) position */
        TORCH,
        /** a stair block made of ore: mine it and put cobblestone or dirt back */
        REPLACE,
        /** ore in the wall (or floor) next to a mined block: whole vein is followed a few blocks out */
        ORE
    }

    public final Type type;
    public final BlockPos pos;

    public QuarryTask(Type type, BlockPos pos) {
        this.type = type;
        this.pos = pos.toImmutable();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof QuarryTask && ((QuarryTask) o).type == type && ((QuarryTask) o).pos.equals(pos);
    }

    @Override
    public int hashCode() {
        return pos.hashCode() * 3 + type.ordinal();
    }

    @Override
    public String toString() {
        return type + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }
}
