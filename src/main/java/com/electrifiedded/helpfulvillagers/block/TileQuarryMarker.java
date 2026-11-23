package com.electrifiedded.helpfulvillagers.block;

import com.electrifiedded.archaiclib.world.DigSafety;
import com.electrifiedded.helpfulvillagers.ModConfig;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.quarry.QuarryArea;
import com.electrifiedded.helpfulvillagers.quarry.QuarrySites;
import com.electrifiedded.helpfulvillagers.quarry.QuarryTask;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * State of one quarry: the area set in the GUI, how far it is dug, and which miners work it. The task list
 * of the current layer lives only on the server and is rebuilt from the world after a reload, so nothing
 * stale is ever saved; only the layer number is.
 */
public class TileQuarryMarker extends TileEntity implements ITickable {

    public static final int F_WIDTH = 0, F_LENGTH = 1, F_BOTTOM = 2, F_ABOVE = 3, F_MINERS = 4, F_MIRROR = 5,
            F_BORDER = 6, F_JUNK = 7, F_PAUSE = 8, F_RESET = 9;
    /** the "miners" slider at its maximum means: no limit */
    public static final int MAX_MINERS = 16;
    public static final int MAX_ABOVE = 24;
    /** a miner that has not reported for this long is no longer counted */
    private static final int CLAIM_TIMEOUT = 200;
    private static final int TORCH_EVERY = 6;

    // --- settings (saved, synced) -------------------------------------------------------------------
    public int width = 16;
    public int length = 16;
    public int bottom = ModConfig.minerTargetY;
    public int above = 3;
    public int maxMiners = MAX_MINERS;
    public boolean mirror;
    public boolean showBorder = true;
    public boolean discardJunk;
    public boolean paused;
    public final List<ItemStack> upgrades = new ArrayList<>();

    // --- progress (saved, synced) -------------------------------------------------------------------
    public boolean started;
    public boolean finished;
    public int layer = Integer.MIN_VALUE;
    public UUID owner;
    public String ownerName = "";

    // --- live info (synced only) --------------------------------------------------------------------
    public final List<String> workerNames = new ArrayList<>();
    public int tasksLeft = -1;
    public String note = "";

    // --- server only ----------------------------------------------------------------------------------
    private java.util.LinkedHashSet<QuarryTask> tasks;
    private boolean registered;
    private final Map<UUID, Claim> claims = new LinkedHashMap<>();
    private final Set<BlockPos> skipped = new HashSet<>();
    /** ore given up on for reasons that may pass (timeout, no way there): tried once more before finishing */
    private final Set<BlockPos> retryOre = new HashSet<>();
    /** the last look over the walls for left-over ore was done (not saved: a reload simply looks again) */
    private boolean sweptOre;
    private long noteTime;
    private QuarryArea area;
    private int syncHash;

    private static final class Claim {
        QuarryTask task;
        /** when the task was handed out */
        long since;
        long time;
        String name;
    }

    // --- geometry -------------------------------------------------------------------------------------

    public EnumFacing facing() {
        if (world == null) return EnumFacing.NORTH;
        IBlockState s = world.getBlockState(pos);
        return s.getBlock() instanceof BlockQuarryMarker ? s.getValue(BlockQuarryMarker.FACING) : EnumFacing.NORTH;
    }

    public QuarryArea area() {
        if (area == null) area = new QuarryArea(pos, facing(), mirror, width, length, above, bottom);
        return area;
    }

    public static int maxUpgrades() {
        int step = Math.max(1, ModConfig.quarryUpgradeSize);
        return Math.max(0, (ModConfig.quarryMaxSize - ModConfig.quarryBaseSize + step - 1) / step);
    }

    public int maxSize() {
        return Math.min(Math.max(ModConfig.quarryBaseSize, ModConfig.quarryMaxSize),
                ModConfig.quarryBaseSize + upgrades.size() * Math.max(1, ModConfig.quarryUpgradeSize));
    }

    public int currentLayer() {
        // the scanned layer even before the first block is dug: the empty layers above the ground are skipped
        // by the scan, and miners must look for work spots down there, not in the air at the top
        return layer != Integer.MIN_VALUE ? Math.min(layer, area().top) : area().top;
    }

    // --- upgrades -------------------------------------------------------------------------------------

    public static boolean isUpgradeItem(ItemStack s) {
        if (s.isEmpty() || s.getItem().getRegistryName() == null) return false;
        String id = s.getItem().getRegistryName().toString();
        for (String e : ModConfig.quarryUpgradeItems) {
            String name = e.trim();
            int meta = -1;
            int at = name.lastIndexOf('@');
            if (at > 0) {
                try { meta = Integer.parseInt(name.substring(at + 1)); } catch (NumberFormatException ignored) {}
                name = name.substring(0, at);
            }
            if (name.equals(id) && (meta < 0 || meta == s.getMetadata())) return true;
        }
        return false;
    }

    /** Puts one upgrade item from the player's hand into the torch. */
    public boolean tryUpgrade(EntityPlayer player, ItemStack held) {
        if (!isUpgradeItem(held) || upgrades.size() >= maxUpgrades()) return false;
        ItemStack one = held.copy();
        one.setCount(1);
        upgrades.add(one);
        if (!player.capabilities.isCreativeMode) held.shrink(1);
        changed();
        return true;
    }

    // --- settings from the GUI ------------------------------------------------------------------------

    public void applyField(int field, int value) {
        QuarryArea a = area();
        boolean geometry = false;
        switch (field) {
            case F_WIDTH: if (!started) { width = MathHelper.clamp(value, QuarryArea.MIN_SIZE, maxSize()); geometry = true; } break;
            case F_LENGTH: if (!started) { length = MathHelper.clamp(value, QuarryArea.MIN_SIZE, maxSize()); geometry = true; } break;
            case F_ABOVE: if (!started) { above = MathHelper.clamp(value, 0, MAX_ABOVE); geometry = true; } break;
            case F_MIRROR: if (!started) { mirror = !mirror; geometry = true; } break;
            case F_BOTTOM:
                bottom = MathHelper.clamp(value, 1, a.ground);
                // a deeper bottom re-opens a finished quarry
                if (finished && bottom < a.bottom) { finished = false; tasks = null; sweptOre = false; }
                break;
            case F_MINERS: maxMiners = MathHelper.clamp(value, 1, MAX_MINERS); break;
            case F_BORDER: showBorder = !showBorder; break;
            case F_JUNK: discardJunk = !discardJunk; break;
            case F_PAUSE:
                paused = !paused;
                if (paused) claims.clear();
                break;
            case F_RESET:
                started = false;
                finished = false;
                paused = false;
                tasks = null;
                skipped.clear();
                retryOre.clear();
                sweptOre = false;
                claims.clear();
                geometry = true;
                break;
            default: return;
        }
        area = null;
        if (geometry) tasks = null;
        if (!started) layer = area().top;
        changed();
    }

    // --- miners ---------------------------------------------------------------------------------------

    public boolean accepts(EntityHelpfulVillager v) {
        if (finished || paused || world == null) return false;
        if (claims.containsKey(v.getUniqueID())) return true;
        return maxMiners >= MAX_MINERS || claims.size() < maxMiners;
    }

    public int workers() {
        return claims.size();
    }

    public boolean isWorker(EntityHelpfulVillager v) {
        return claims.containsKey(v.getUniqueID());
    }

    /** A miner says it still works here (called every tick it is assigned). */
    public void heartbeat(EntityHelpfulVillager v) {
        Claim c = claims.get(v.getUniqueID());
        if (c == null) {
            c = new Claim();
            claims.put(v.getUniqueID(), c);
        }
        c.name = v.getDisplayName().getUnformattedText();
        c.time = world.getTotalWorldTime();
    }

    public void release(EntityHelpfulVillager v) {
        claims.remove(v.getUniqueID());
    }

    /** Positions other miners are working on right now. */
    public List<BlockPos> othersTargets(EntityHelpfulVillager v) {
        List<BlockPos> out = new ArrayList<>();
        for (Map.Entry<UUID, Claim> e : claims.entrySet()) {
            if (!e.getKey().equals(v.getUniqueID()) && e.getValue().task != null) out.add(e.getValue().task.pos);
        }
        return out;
    }

    /**
     * The next job for this miner in the current layer: its own claim if still valid, otherwise the nearest
     * free block that is at least 3 blocks away from what the others dig, preferring the miner's own strip
     * of the pit so a crew spreads out instead of queuing behind each other.
     */
    public QuarryTask nextTask(EntityHelpfulVillager v) {
        return nextTask(v, java.util.Collections.emptySet());
    }

    /** Same, never handing out a block in {@code occupied} (other villagers stand on those). */
    public QuarryTask nextTask(EntityHelpfulVillager v, Set<BlockPos> occupied) {
        ensureTasks();
        if (tasks == null || tasks.isEmpty()) return null;
        heartbeat(v);
        Claim mine = claims.get(v.getUniqueID());
        if (mine.task != null) {
            if (tasks.contains(mine.task) && valid(mine.task) && !occupied.contains(mine.task.pos)) return mine.task;
            if (!occupied.contains(mine.task.pos)) tasks.remove(mine.task);
            mine.task = null;
        }
        List<BlockPos> others = othersTargets(v);
        int index = 0, n = claims.size();
        for (UUID id : claims.keySet()) {
            if (id.equals(v.getUniqueID())) break;
            index++;
        }
        for (int attempt = 0; attempt < 64 && !tasks.isEmpty(); attempt++) {
            QuarryTask best = pick(v, others, occupied, index, n, true);
            if (best == null) best = pick(v, others, occupied, index, n, false);
            if (best == null) best = steal(v, occupied);
            if (best == null) {
                if (world.getTotalWorldTime() % 100 == 0) com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} no task for {}: tasks={} others={} occupied={}", pos, v.getEntityId(), tasks, others, occupied);
                return null;
            }
            if (!valid(best)) {
                tasks.remove(best);
                continue;
            }
            mine.task = best;
            mine.since = world.getTotalWorldTime();
            return best;
        }
        return null;
    }

    /** Drops the block this miner had (it walks off for a while); it gets a new one when back. */
    public void dropTask(EntityHelpfulVillager v) {
        Claim c = claims.get(v.getUniqueID());
        if (c != null) c.task = null;
    }

    /**
     * Nothing free is left, but blocks are claimed by miners that are not at them: one that walked away,
     * is stuck somewhere, or has sat on it for half a minute. Takes the nearest such block over, so the
     * crew never stands around a layer that is done except for somebody else's block.
     */
    private QuarryTask steal(EntityHelpfulVillager v, Set<BlockPos> occupied) {
        long now = world.getTotalWorldTime();
        Claim from = null;
        double bd = Double.MAX_VALUE;
        for (Map.Entry<UUID, Claim> e : claims.entrySet()) {
            Claim c = e.getValue();
            if (e.getKey().equals(v.getUniqueID()) || c.task == null || !tasks.contains(c.task) || occupied.contains(c.task.pos)) continue;
            net.minecraft.entity.Entity holder = world instanceof net.minecraft.world.WorldServer
                    ? ((net.minecraft.world.WorldServer) world).getEntityFromUuid(e.getKey()) : null;
            double hd = holder == null || !holder.isEntityAlive() ? Double.MAX_VALUE
                    : holder.getDistanceSq(c.task.pos.getX() + 0.5, c.task.pos.getY() + 0.5, c.task.pos.getZ() + 0.5);
            boolean away = hd > 6 * 6;
            boolean slow = now - c.since > 600;
            if (!away && !slow) continue;
            double d = v.getDistanceSqToCenter(c.task.pos);
            if (d < hd && d < bd) { bd = d; from = c; }
        }
        if (from == null) return null;
        QuarryTask t = from.task;
        from.task = null;
        return t;
    }

    private QuarryTask pick(EntityHelpfulVillager v, List<BlockPos> others, Set<BlockPos> occupied, int index, int n, boolean spaced) {
        QuarryArea a = area();
        double stripe = n > 1 ? (index + 0.5) * a.width / n : -1;
        QuarryTask best = null;
        double bd = Double.MAX_VALUE;
        for (QuarryTask t : tasks) {
            if (occupied.contains(t.pos)) continue;
            boolean clash = false;
            for (BlockPos o : others) {
                if (o.equals(t.pos)) { clash = true; break; }
                if (spaced && Math.abs(o.getX() - t.pos.getX()) < 3 && Math.abs(o.getZ() - t.pos.getZ()) < 3
                        && Math.abs(o.getY() - t.pos.getY()) < 3) { clash = true; break; }
            }
            if (clash) continue;
            double score = v.getDistanceSqToCenter(t.pos);
            if (stripe >= 0) {
                int[] l = a.local(t.pos.getX(), t.pos.getZ());
                if (l != null) score += (l[0] - stripe) * (l[0] - stripe) * 0.6;
            }
            // liquids first (they spread), torches last
            if (t.type == QuarryTask.Type.DIG && DigSafety.isLiquid(world.getBlockState(t.pos))) score -= 10_000;
            if (t.type == QuarryTask.Type.TORCH) score += 400;
            if (score < bd) { bd = score; best = t; }
        }
        return best;
    }

    /** A block of the current layer that still has to be mined or filled (nobody should wait on it). */
    public boolean isPending(BlockPos p) {
        return tasks != null && (tasks.contains(new QuarryTask(QuarryTask.Type.DIG, p))
                || tasks.contains(new QuarryTask(QuarryTask.Type.FILL, p)));
    }

    public void done(EntityHelpfulVillager v, QuarryTask t) {
        if (tasks != null) tasks.remove(t);
        if (t.type == QuarryTask.Type.DIG || t.type == QuarryTask.Type.ORE || t.type == QuarryTask.Type.REPLACE) addExposedOre(t.pos);
        Claim c = claims.get(v.getUniqueID());
        if (c != null && t.equals(c.task)) c.task = null;
        if (!started) {
            started = true;
            changed();
        }
    }

    /** The task cannot be done safely (lava and nothing to seal it with...): leave that block alone. */
    public void skip(EntityHelpfulVillager v, QuarryTask t) {
        skip(v, t, true);
    }

    /** {@code retry}: an ore block skipped for a passing reason is tried again in the final sweep. */
    public void skip(EntityHelpfulVillager v, QuarryTask t, boolean retry) {
        skipped.add(t.pos);
        if (retry && (t.type == QuarryTask.Type.ORE || t.type == QuarryTask.Type.REPLACE)) retryOre.add(t.pos);
        // not mined: nothing new is exposed, so no ore search around it
        if (tasks != null) tasks.remove(t);
        Claim c = claims.get(v.getUniqueID());
        if (c != null && t.equals(c.task)) c.task = null;
    }

    public void note(String key) {
        noteTime = world.getTotalWorldTime();
        if (!key.equals(note)) {
            note = key;
            changed();
        }
    }

    // --- task list ------------------------------------------------------------------------------------

    private boolean areaLoaded() {
        AxisAlignedBB b = area().bounds();
        return world.isAreaLoaded(new BlockPos(b.minX - 1, 64, b.minZ - 1), new BlockPos(b.maxX + 1, 64, b.maxZ + 1));
    }

    /** Builds the task list of the current layer, going down past empty layers (a few per call). */
    private void ensureTasks() {
        if (finished || paused || world == null || world.isRemote) return;
        if (tasks != null && !tasks.isEmpty()) return;
        QuarryArea a = area();
        if (!areaLoaded()) {
            note("unloaded");
            return;
        }
        if (layer == Integer.MIN_VALUE || layer > a.top) layer = a.top;
        for (int n = 0; n < 6; n++) {
            if (layer < a.bottom) {
                // before calling it done: one more look at the whole pit for ore left in walls and floor
                if (!sweptOre) {
                    sweptOre = true;
                    skipped.removeAll(retryOre);
                    retryOre.clear();
                    List<QuarryTask> left = exposedOre(a, a.bottom - 1, a.top);
                    if (!left.isEmpty()) {
                        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} final sweep: {} ore left", pos, left.size());
                        tasks = new java.util.LinkedHashSet<>(left);
                        changed();
                        return;
                    }
                }
                finish();
                return;
            }
            List<QuarryTask> t = scan(a, layer);
            // the layer is done: ore that shows in its walls (caves, veins out of reach of the dug blocks)
            if (t.isEmpty()) t = exposedOre(a, layer, layer);
            if (!t.isEmpty()) {
                tasks = new java.util.LinkedHashSet<>(t);
                changed();
                return;
            }
            layer--;
        }
        tasks = null;
        changed();
    }

    private List<QuarryTask> scan(QuarryArea a, int y) {
        List<QuarryTask> out = new ArrayList<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int i = 0; i < a.width; i++) {
            for (int j = 0; j < a.length; j++) {
                m.setPos(a.x(i, j), y, a.z(i, j));
                if (!skipped.contains(m)) {
                    IBlockState s = world.getBlockState(m);
                    if (a.isStair(i, j, y)) {
                        if (needsFill(m, s)) out.add(new QuarryTask(QuarryTask.Type.FILL, m));
                        else if (needsReplace(m, s)) out.add(new QuarryTask(QuarryTask.Type.REPLACE, m));
                    } else if (needsDig(m, s)) {
                        out.add(new QuarryTask(QuarryTask.Type.DIG, m));
                    }
                }
                // liquid that flowed back into the cleared layers above
                for (int dy = 1; dy <= 2 && y + dy <= a.top; dy++) {
                    BlockPos q = new BlockPos(m.getX(), y + dy, m.getZ());
                    if (!a.isStair(i, j, y + dy) && !skipped.contains(q) && DigSafety.isLiquid(world.getBlockState(q))) {
                        out.add(new QuarryTask(QuarryTask.Type.DIG, q));
                    }
                }
            }
        }
        // the staircase above this layer: a stair broken since (a creeper, the player, gravel) is put back,
        // or nobody climbs out any more
        for (int sy = y + 1; sy <= a.ground; sy++) {
            BlockPos st = a.stairAt(sy);
            if (!skipped.contains(st) && world.isBlockLoaded(st) && needsFill(st, world.getBlockState(st))) {
                out.add(new QuarryTask(QuarryTask.Type.FILL, st));
            }
        }
        // a torch on the wall every few steps of the staircase
        if (y <= a.ground && a.stairIndexAt(y) % TORCH_EVERY == TORCH_EVERY / 2) {
            BlockPos t = torchSpot(a, y);
            if (t != null) out.add(new QuarryTask(QuarryTask.Type.TORCH, t));
        }
        return out;
    }

    /** Air above the stair of layer y with a solid pit wall behind it, or null. */
    private BlockPos torchSpot(QuarryArea a, int y) {
        BlockPos stair = a.stairAt(y);
        BlockPos at = stair.up();
        if (!world.isAirBlock(at)) return null;
        return wallFacing(a, at) != null ? at : null;
    }

    /** Direction a wall torch at {@code at} points (away from the pit wall it hangs on), or null. */
    public EnumFacing wallFacing(QuarryArea a, BlockPos at) {
        int[] l = a.local(at.getX(), at.getZ());
        if (l == null) return null;
        for (EnumFacing out : a.outward(l[0], l[1])) {
            BlockPos wall = at.offset(out);
            if (world.isSideSolid(wall, out.getOpposite(), false)) return out.getOpposite();
        }
        return null;
    }

    public boolean needsDig(BlockPos p, IBlockState s) {
        if (s.getBlock().isAir(s, world, p)) return false;
        if (s.getBlock() instanceof BlockQuarryMarker) return false;
        // the miners' own torches: they drop off by themselves when the floor under them is mined
        if (s.getBlock() == Blocks.TORCH) return false;
        if (DigSafety.isLiquid(s)) return true;
        if (s.getBlockHardness(world, p) < 0) return false;
        // chests, spawners, machines: left for the player
        return !s.getBlock().hasTileEntity(s);
    }

    public boolean needsFill(BlockPos p, IBlockState s) {
        if (s.getBlockHardness(world, p) < 0) return false;
        if (s.getBlock().hasTileEntity(s) && !DigSafety.isLiquid(s)) return false;
        return !s.getMaterial().blocksMovement() || DigSafety.isLiquid(s) || DigSafety.falls(s);
    }

    /** Ore in the staircase: worth taking, the stair gets a plain block instead. */
    public boolean needsReplace(BlockPos p, IBlockState s) {
        return s.getBlockHardness(world, p) >= 0 && !s.getBlock().hasTileEntity(s)
                && com.electrifiedded.helpfulvillagers.ai.job.MinerJob.isOre(s);
    }

    /**
     * Ore between {@code y0} and {@code y1} that a miner can see from the pit: blocks touching a pit cell or
     * the floor under it, plus the rest of their vein up to {@link #VEIN_REACH} out of the wall.
     */
    private List<QuarryTask> exposedOre(QuarryArea a, int y0, int y1) {
        Set<BlockPos> found = new java.util.LinkedHashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        AxisAlignedBB near = a.bounds().grow(VEIN_REACH, 0, VEIN_REACH).expand(0, -2, 0).expand(0, 1, 0);
        for (int y = Math.max(y0, a.bottom); y <= Math.min(y1, a.top); y++) {
            for (int i = 0; i < a.width; i++) {
                for (int j = 0; j < a.length; j++) {
                    boolean edge = i == 0 || j == 0 || i == a.width - 1 || j == a.length - 1;
                    if (!edge && y != a.bottom) continue;
                    BlockPos c = a.cell(i, j, y);
                    if (!world.isBlockLoaded(c) || world.getBlockState(c).getMaterial().blocksMovement()) continue;
                    for (EnumFacing f : EnumFacing.values()) {
                        BlockPos n = c.offset(f);
                        if (a.contains(n) || found.contains(n) || skipped.contains(n)) continue;
                        if (!world.isBlockLoaded(n) || !needsReplace(n, world.getBlockState(n))) continue;
                        found.add(n);
                        queue.add(n);
                    }
                }
            }
        }
        while (!queue.isEmpty() && found.size() < 512) {
            BlockPos p = queue.poll();
            for (EnumFacing f : EnumFacing.values()) {
                BlockPos n = p.offset(f);
                if (a.contains(n) || found.contains(n) || skipped.contains(n)) continue;
                if (!near.contains(new net.minecraft.util.math.Vec3d(n.getX() + 0.5, n.getY() + 0.5, n.getZ() + 0.5))) continue;
                if (!world.isBlockLoaded(n) || !needsReplace(n, world.getBlockState(n))) continue;
                found.add(n);
                queue.add(n);
            }
        }
        List<QuarryTask> out = new ArrayList<>();
        for (BlockPos p : found) out.add(new QuarryTask(QuarryTask.Type.ORE, p));
        return out;
    }

    /** How far out of the pit wall ore veins are followed. */
    private static final int VEIN_REACH = 3;

    /** A mined block opened the wall: ore touching it (outside the pit, or under its floor) joins the layer's tasks. */
    private void addExposedOre(BlockPos p) {
        if (tasks == null) return;
        QuarryArea a = area();
        AxisAlignedBB near = a.bounds().grow(VEIN_REACH, 0, VEIN_REACH).expand(0, -2, 0).expand(0, 1, 0);
        for (EnumFacing f : EnumFacing.values()) {
            BlockPos n = p.offset(f);
            // inside the pit it is dug with its layer anyway
            if (a.contains(n) || skipped.contains(n)) continue;
            if (!near.contains(new net.minecraft.util.math.Vec3d(n.getX() + 0.5, n.getY() + 0.5, n.getZ() + 0.5))) continue;
            if (!world.isBlockLoaded(n)) continue;
            if (needsReplace(n, world.getBlockState(n))) tasks.add(new QuarryTask(QuarryTask.Type.ORE, n));
        }
    }

    public boolean valid(QuarryTask t) {
        if (!world.isBlockLoaded(t.pos)) return false;
        IBlockState s = world.getBlockState(t.pos);
        switch (t.type) {
            case DIG: return needsDig(t.pos, s);
            case FILL: return needsFill(t.pos, s);
            case TORCH: return world.isAirBlock(t.pos) && wallFacing(area(), t.pos) != null;
            case REPLACE:
            case ORE: return needsReplace(t.pos, s);
            default: return false;
        }
    }

    private void finish() {
        finished = true;
        tasks = null;
        claims.clear();
        changed();
        if (owner != null) {
            EntityPlayer p = world.getPlayerEntityByUUID(owner);
            if (p != null) p.sendMessage(new TextComponentTranslation("msg.helpfulvillagers.quarry_done",
                    pos.getX(), pos.getY(), pos.getZ()));
        }
    }

    // --- ticking --------------------------------------------------------------------------------------

    @Override
    public void update() {
        if (world.isRemote) return;
        if (!registered) {
            registered = true;
            QuarrySites.add(world, pos);
        }
        long now = world.getTotalWorldTime();
        if (now % 20 == 0) {
            claims.values().removeIf(c -> now - c.time > CLAIM_TIMEOUT);
            if (!note.isEmpty() && now - noteTime > 1200) note = "";
            workerNames.clear();
            for (Claim c : claims.values()) workerNames.add(c.name == null ? "?" : c.name);
            tasksLeft = tasks == null ? -1 : tasks.size();
            int h = syncKey();
            if (h != syncHash) {
                syncHash = h;
                sync();
            }
        }
    }

    private int syncKey() {
        return java.util.Objects.hash(workerNames, tasksLeft / 8, note, layer, started, finished, paused);
    }

    private void changed() {
        markDirty();
        sync();
    }

    private void sync() {
        if (world == null || world.isRemote) return;
        IBlockState s = world.getBlockState(pos);
        world.notifyBlockUpdate(pos, s, s, 3);
    }

    // --- lifecycle ------------------------------------------------------------------------------------

    @Override
    public void onLoad() {
        if (world != null && !world.isRemote) QuarrySites.add(world, pos);
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (world != null) QuarrySites.remove(world, pos);
    }

    @Override
    public void onChunkUnload() {
        if (world != null) QuarrySites.remove(world, pos);
    }

    @Override
    public boolean shouldRefresh(World world, BlockPos pos, IBlockState oldState, IBlockState newState) {
        return oldState.getBlock() != newState.getBlock();
    }

    @Override
    public AxisAlignedBB getRenderBoundingBox() {
        return INFINITE_EXTENT_AABB;
    }

    @Override
    public double getMaxRenderDistanceSquared() {
        return 256 * 256;
    }

    // --- NBT ------------------------------------------------------------------------------------------

    private void writeSettings(NBTTagCompound t) {
        t.setInteger("Width", width);
        t.setInteger("Length", length);
        t.setInteger("Bottom", bottom);
        t.setInteger("Above", above);
        t.setInteger("MaxMiners", maxMiners);
        t.setBoolean("Mirror", mirror);
        t.setBoolean("Border", showBorder);
        t.setBoolean("Junk", discardJunk);
        t.setBoolean("Paused", paused);
        NBTTagList up = new NBTTagList();
        for (ItemStack s : upgrades) up.appendTag(s.writeToNBT(new NBTTagCompound()));
        t.setTag("Upgrades", up);
        t.setBoolean("Started", started);
        t.setBoolean("Finished", finished);
        t.setInteger("Layer", layer);
        t.setString("OwnerName", ownerName == null ? "" : ownerName);
    }

    private void readSettings(NBTTagCompound t) {
        width = t.getInteger("Width");
        length = t.getInteger("Length");
        bottom = t.getInteger("Bottom");
        above = t.getInteger("Above");
        maxMiners = t.getInteger("MaxMiners");
        mirror = t.getBoolean("Mirror");
        showBorder = t.getBoolean("Border");
        discardJunk = t.getBoolean("Junk");
        paused = t.getBoolean("Paused");
        upgrades.clear();
        NBTTagList up = t.getTagList("Upgrades", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < up.tagCount(); i++) {
            ItemStack s = new ItemStack(up.getCompoundTagAt(i));
            if (!s.isEmpty()) upgrades.add(s);
        }
        started = t.getBoolean("Started");
        finished = t.getBoolean("Finished");
        layer = t.hasKey("Layer") ? t.getInteger("Layer") : Integer.MIN_VALUE;
        ownerName = t.getString("OwnerName");
        area = null;
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound t) {
        super.writeToNBT(t);
        writeSettings(t);
        if (owner != null) t.setUniqueId("Owner", owner);
        return t;
    }

    @Override
    public void readFromNBT(NBTTagCompound t) {
        super.readFromNBT(t);
        readSettings(t);
        owner = t.hasUniqueId("Owner") ? t.getUniqueId("Owner") : null;
        tasks = null;
    }

    @Override
    public NBTTagCompound getUpdateTag() {
        NBTTagCompound t = super.writeToNBT(new NBTTagCompound());
        writeSettings(t);
        NBTTagList w = new NBTTagList();
        for (String n : workerNames) w.appendTag(new NBTTagString(n));
        t.setTag("Workers", w);
        t.setInteger("TasksLeft", tasksLeft);
        t.setString("Note", note);
        return t;
    }

    @Override
    public void handleUpdateTag(NBTTagCompound t) {
        super.readFromNBT(t);
        readSync(t);
    }

    private void readSync(NBTTagCompound t) {
        readSettings(t);
        workerNames.clear();
        NBTTagList w = t.getTagList("Workers", Constants.NBT.TAG_STRING);
        for (int i = 0; i < w.tagCount(); i++) workerNames.add(w.getStringTagAt(i));
        tasksLeft = t.getInteger("TasksLeft");
        note = t.getString("Note");
    }

    @Override
    public SPacketUpdateTileEntity getUpdatePacket() {
        return new SPacketUpdateTileEntity(pos, 0, getUpdateTag());
    }

    @Override
    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
        readSync(pkt.getNbtCompound());
    }

    /** One line for /hvdebug. */
    public String debug() {
        return "quarry " + pos + " " + facing() + " " + width + "x" + length + " bottom=" + bottom + " above=" + above
                + " layer=" + currentLayer() + " tasks=" + (tasks == null ? "-" : tasks.size() + (tasks.size() <= 3 ? tasks.toString() : ""))  + " workers=" + claims.size() + claims.values().stream().map(c -> String.valueOf(c.task)).collect(java.util.stream.Collectors.toList())
                + "/" + (maxMiners >= MAX_MINERS ? "all" : maxMiners) + " skipped=" + skipped.size()
                + (started ? " started" : "") + (finished ? " finished" : "") + (paused ? " paused" : "")
                + (note.isEmpty() ? "" : " note=" + note) + " up=" + upgrades.size();
    }
}
