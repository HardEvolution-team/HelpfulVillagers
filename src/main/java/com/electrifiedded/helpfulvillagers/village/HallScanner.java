package com.electrifiedded.helpfulvillagers.village;

import com.electrifiedded.helpfulvillagers.entity.Profession;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockWorkbench;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.tileentity.TileEntity;
import com.electrifiedded.archaiclib.storage.StorageAccess;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds guild halls: an item frame with a job symbol near a wooden door marks the hall, and the hall is
 * the room behind that door.
 * <p>
 * Every frame counts on its own: several frames (different jobs) may share one building and one door, and
 * every job hall of the village is found, not just the first. The room is a flood fill of walkable cells;
 * a properly closed room is preferred, but a building that "leaks" (open window, missing roof block, glass
 * roof, a vanilla hut with an open side) still works: then the hall is the covered area right behind the door.
 */
public final class HallScanner {

    private static final int MAX_ROOM_CELLS = 4000;
    /** how far from its door a room may reach before it counts as "outside" */
    private static final int MAX_ROOM_REACH = 24;
    /** size of the fallback work area when the building is not closed */
    private static final int OPEN_HALL_REACH = 16;
    private static final int ROOM_HEIGHT = 6;
    private static final int MAX_FENCE = 600;

    /** Frames of the last scan that did not make a hall, with the reason (/hvdebug halls). */
    public static volatile List<String> lastRejects = new ArrayList<>();

    private HallScanner() {}

    public static List<GuildHall> scan(World world, AxisAlignedBB area) {
        List<GuildHall> halls = new ArrayList<>();
        Map<BlockPos, EnumSet<Profession>> usedDoors = new HashMap<>();
        // one room per door and side is enough even if several jobs share it
        Map<BlockPos, Room> rooms = new HashMap<>();
        List<String> rejects = new ArrayList<>();
        for (EntityItemFrame frame : world.getEntitiesWithinAABB(EntityItemFrame.class, area)) {
            Profession prof = Profession.forHallSymbol(frame.getDisplayedItem());
            if (prof == null || frame.facingDirection == null) continue;
            BlockPos door = findDoor(world, frame);
            if (door == null) { rejects.add(prof.name + "@" + frame.getHangingPosition() + ": no wooden door near"); continue; }
            EnumSet<Profession> jobs = usedDoors.computeIfAbsent(door, k -> EnumSet.noneOf(Profession.class));
            if (!jobs.add(prof)) continue;
            Room room = rooms.get(door);
            if (room == null) {
                room = findRoom(world, door, frame);
                if (room == null) { rejects.add(prof.name + " door " + door + ": no room behind it"); continue; }
                rooms.put(door, room);
            }
            GuildHall hall = buildHall(world, prof, door, room);
            if (hall != null) halls.add(hall);
            else rejects.add(prof.name + " door " + door + ": nowhere to stand");
        }
        lastRejects = rejects;
        return halls;
    }

    private static boolean isWoodenDoor(IBlockState s) {
        return s.getBlock() instanceof BlockDoor && s.getMaterial() == Material.WOOD;
    }

    /** The wooden door nearest to the frame (within 3 blocks around and below it, 2 above). */
    private static BlockPos findDoor(World world, EntityItemFrame frame) {
        BlockPos center = frame.getHangingPosition().offset(frame.facingDirection);
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.getAllInBoxMutable(center.add(-3, -3, -3), center.add(3, 2, 3))) {
            IBlockState s = world.getBlockState(p);
            if (!isWoodenDoor(s)) continue;
            BlockPos lower = s.getValue(BlockDoor.HALF) == BlockDoor.EnumDoorHalf.LOWER ? p.toImmutable() : p.down();
            double d = lower.distanceSq(center);
            if (d < bestDist) { bestDist = d; best = lower; }
        }
        return best;
    }

    static boolean walkable(World world, BlockPos p) {
        IBlockState s = world.getBlockState(p);
        if (s.getBlock() instanceof BlockDoor || s.getBlock() instanceof BlockFenceGate) return false;
        return !s.getMaterial().blocksMovement() && !s.getMaterial().isLiquid();
    }

    /** Is there a roof (any solid block, glass included) above this cell? */
    private static boolean covered(World world, BlockPos p) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(p);
        for (int dy = 1; dy <= 24; dy++) {
            m.setY(p.getY() + dy);
            if (world.getBlockState(m).getMaterial().blocksMovement()) return true;
        }
        return false;
    }

    private static final class Room {
        final Set<BlockPos> cells;
        final BlockPos entrance;

        Room(Set<BlockPos> cells, BlockPos entrance) {
            this.cells = cells;
            this.entrance = entrance;
        }
    }

    private static Room findRoom(World world, BlockPos door, EntityItemFrame frame) {
        IBlockState doorState = world.getBlockState(door);
        if (!isWoodenDoor(doorState)) return null;
        EnumFacing facing = doorState.getValue(BlockDoor.FACING);
        BlockPos a = door.offset(facing), b = door.offset(facing.getOpposite());
        Set<BlockPos> roomA = flood(world, door, a, MAX_ROOM_REACH, true);
        Set<BlockPos> roomB = flood(world, door, b, MAX_ROOM_REACH, true);
        BlockPos frameCell = frame.getHangingPosition().offset(frame.facingDirection);
        if (roomA != null && roomB != null) {
            // door between two closed rooms: the frame hangs on the outside like a sign, so the hall is
            // the room without the frame; if that does not decide it, the smaller room is the hall
            boolean frameInA = roomA.contains(frameCell), frameInB = roomB.contains(frameCell);
            if (frameInA != frameInB) return frameInA ? new Room(roomB, a) : new Room(roomA, b);
            return roomA.size() <= roomB.size() ? new Room(roomA, b) : new Room(roomB, a);
        }
        if (roomA != null) return new Room(roomA, b);
        if (roomB != null) return new Room(roomB, a);
        // not a closed building: take the covered area right behind the door
        Set<BlockPos> openA = flood(world, door, a, OPEN_HALL_REACH, false);
        Set<BlockPos> openB = flood(world, door, b, OPEN_HALL_REACH, false);
        int coverA = coveredCount(world, openA), coverB = coveredCount(world, openB);
        if (coverA == 0 && coverB == 0) {
            // no roof on either side: the frame side is the street
            boolean frameSideA = openA != null && openA.contains(frameCell);
            if (frameSideA && openB != null) return new Room(openB, a);
            if (openA != null) return new Room(openA, b);
            return openB != null ? new Room(openB, a) : null;
        }
        return coverA >= coverB ? new Room(openA, b) : new Room(openB, a);
    }

    private static int coveredCount(World world, Set<BlockPos> cells) {
        if (cells == null) return 0;
        int n = 0;
        for (BlockPos p : cells) if (covered(world, p)) n++;
        return n;
    }

    /**
     * Flood fill of walkable cells starting at {@code start}, at most {@code reach} blocks from the door.
     * With {@code mustClose} the fill fails (null) when it gets out: past the reach, too big, or into
     * a cell with nothing above it; without, it simply stops at the reach.
     */
    private static Set<BlockPos> flood(World world, BlockPos door, BlockPos start, int reach, boolean mustClose) {
        if (!walkable(world, start)) return null;
        // an open hall only gets head room, so it does not spill over low walls into the street
        int minY = door.getY() - 1, maxY = door.getY() + (mustClose ? ROOM_HEIGHT : 1);
        // no roof at all (open hut): keep the old small area right behind the door
        boolean roofed = !mustClose && covered(world, start);
        if (!mustClose && !roofed) reach = Math.min(reach, 6);
        int reachSq = reach * reach;
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (EnumFacing f : EnumFacing.values()) {
                BlockPos n = p.offset(f);
                if (n.getY() < minY || n.getY() > maxY || seen.contains(n)) continue;
                if (!world.isBlockLoaded(n)) { if (mustClose) return null; continue; }
                if (!walkable(world, n)) continue;
                int dx = n.getX() - door.getX(), dz = n.getZ() - door.getZ();
                if (dx * dx + dz * dz > reachSq) { if (mustClose) return null; continue; }
                // a leaky building: grow only under the roof, so the whole covered house counts (before, only
                // 6 blocks behind the door did and the chests further in were not part of the hall)
                if (roofed && !covered(world, n)) continue;
                // a room that reaches open sky above its top layer is not closed
                if (mustClose && n.getY() == maxY && !covered(world, n)) return null;
                seen.add(n);
                if (seen.size() > MAX_ROOM_CELLS) { if (mustClose) return null; break; }
                queue.add(n);
            }
        }
        return seen;
    }

    private static GuildHall buildHall(World world, Profession prof, BlockPos door, Room room) {
        Set<BlockPos> chests = new LinkedHashSet<>(), furnaces = new LinkedHashSet<>(), benches = new LinkedHashSet<>();
        for (BlockPos cell : room.cells) {
            for (EnumFacing f : EnumFacing.values()) {
                BlockPos n = cell.offset(f);
                if (room.cells.contains(n)) continue;
                Block block = world.getBlockState(n).getBlock();
                TileEntity te = world.getTileEntity(n);
                if (te instanceof TileEntityFurnace) furnaces.add(n);
                else if (te != null && StorageAccess.isStorage(te)) chests.add(n);
                else if (block instanceof BlockWorkbench) benches.add(n);
            }
        }
        List<BlockPos> pasture = prof == Profession.RANCHER ? findPasture(world, room.cells, room.entrance) : new ArrayList<>();
        Set<BlockPos> standable = new LinkedHashSet<>();
        for (BlockPos cell : room.cells) {
            if (canStand(world, room.cells, cell) && cell.distanceSq(door) > 2.0) standable.add(cell);
        }
        // tiny hall: allow the cells right at the door as well
        if (standable.isEmpty()) {
            for (BlockPos cell : room.cells) if (canStand(world, room.cells, cell)) standable.add(cell);
        }
        if (standable.isEmpty()) return null;
        return new GuildHall(prof, door, room.entrance, standable, new ArrayList<>(chests), new ArrayList<>(furnaces),
                new ArrayList<>(benches), pasture);
    }

    /**
     * A cell a villager can actually stand in: two blocks of head room and a real floor below.
     * Chests, furnaces, workbenches and beds are not a floor (no more villagers parked on the furniture).
     */
    private static boolean canStand(World world, Set<BlockPos> room, BlockPos cell) {
        if (room.contains(cell.down())) return false;
        if (!room.contains(cell.up()) && !walkable(world, cell.up())) return false;
        BlockPos below = cell.down();
        IBlockState floor = world.getBlockState(below);
        if (!floor.getMaterial().blocksMovement()) return false;
        if (world.getTileEntity(below) != null || floor.getBlock() instanceof BlockWorkbench
                || floor.getBlock() instanceof net.minecraft.block.BlockBed || floor.getBlock() instanceof BlockFence) return false;
        return true;
    }

    private static boolean isFence(World world, BlockPos p) {
        Block b = world.getBlockState(p).getBlock();
        return b instanceof BlockFence || b instanceof BlockFenceGate;
    }

    /** Fenced area touching the hall (or right outside its door). */
    private static List<BlockPos> findPasture(World world, Set<BlockPos> room, BlockPos entrance) {
        BlockPos seed = null;
        Set<BlockPos> probe = new LinkedHashSet<>(room);
        probe.add(entrance);
        search:
        for (BlockPos cell : probe) {
            for (BlockPos p : BlockPos.getAllInBoxMutable(cell.add(-3, -1, -3), cell.add(3, 1, 3))) {
                if (isFence(world, p)) { seed = p.toImmutable(); break search; }
            }
        }
        if (seed == null) return new ArrayList<>();
        Set<BlockPos> fence = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        fence.add(seed);
        queue.add(seed);
        while (!queue.isEmpty() && fence.size() < MAX_FENCE) {
            BlockPos p = queue.poll();
            for (BlockPos n : BlockPos.getAllInBoxMutable(p.add(-1, -1, -1), p.add(1, 1, 1))) {
                if (!fence.contains(n) && isFence(world, n)) {
                    BlockPos im = n.toImmutable();
                    fence.add(im);
                    queue.add(im);
                }
            }
        }
        int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE, top = Integer.MIN_VALUE;
        for (BlockPos p : fence) {
            x0 = Math.min(x0, p.getX()); x1 = Math.max(x1, p.getX());
            z0 = Math.min(z0, p.getZ()); z1 = Math.max(z1, p.getZ());
            top = Math.max(top, p.getY());
        }
        List<BlockPos> cells = new ArrayList<>();
        for (int x = x0 + 1; x < x1; x++) {
            for (int z = z0 + 1; z < z1; z++) {
                for (int y = top + 1; y > top - 6; y--) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (room.contains(p)) break;
                    if (walkable(world, p) && world.getBlockState(p.down()).getMaterial().blocksMovement() && !isFence(world, p.down())) {
                        cells.add(p);
                        break;
                    }
                }
            }
        }
        return cells;
    }
}
