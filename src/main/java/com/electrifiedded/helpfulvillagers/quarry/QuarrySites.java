package com.electrifiedded.helpfulvillagers.quarry;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Marker torches currently loaded on the server, per dimension. Miners can only work a quarry whose
 * chunks are loaded anyway, so the tile entities register themselves on load and leave on unload.
 */
public final class QuarrySites {

    private static final Map<Integer, Set<BlockPos>> SITES = new HashMap<>();

    private QuarrySites() {}

    public static synchronized void add(World world, BlockPos pos) {
        if (world.isRemote) return;
        SITES.computeIfAbsent(world.provider.getDimension(), d -> new LinkedHashSet<>()).add(pos.toImmutable());
    }

    public static synchronized void remove(World world, BlockPos pos) {
        if (world.isRemote) return;
        Set<BlockPos> s = SITES.get(world.provider.getDimension());
        if (s != null) s.remove(pos);
    }

    public static synchronized List<BlockPos> in(World world) {
        Set<BlockPos> s = SITES.get(world.provider.getDimension());
        return s == null ? new ArrayList<>() : new ArrayList<>(s);
    }

    public static synchronized void clear(World world) {
        SITES.remove(world.provider.getDimension());
    }
}
