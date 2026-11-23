package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.archaiclib.world.DigSafety;
import com.electrifiedded.helpfulvillagers.ModConfig;
import com.electrifiedded.helpfulvillagers.block.TileQuarryMarker;
import com.electrifiedded.helpfulvillagers.craft.CraftOrder;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import com.electrifiedded.helpfulvillagers.quarry.QuarryArea;
import com.electrifiedded.helpfulvillagers.quarry.QuarrySites;
import com.electrifiedded.helpfulvillagers.quarry.QuarryTask;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.InventoryUtil;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;

import java.util.List;
import java.util.function.Predicate;

/**
 * A miner working a quarry marked with a marker torch. Several miners share one quarry: the marker hands
 * out blocks of the current layer so that they stay apart, every miner prefers its own strip of the pit,
 * and the next layer starts only when this one is clear, so nobody digs the floor out from under another.
 * <p>
 * Safety: before a block is mined, liquids touching it are dealt with (water bucket: lava turns into
 * obsidian/cobblestone; empty bucket: the source is scooped up; otherwise the liquid is walled off with
 * a filler block, which is then mined like anything else). Miners only stand where no lava is within a
 * block, put out fire with a water bucket, and get out at once if they end up in lava anyway.
 * <p>
 * Supplies: torches come from the village chests, or the miner places a craft order for itself and
 * makes them from what the chests hold (coal or charcoal and sticks).
 */
final class QuarryWork {

    private static final Predicate<ItemStack> TORCH = s -> s.getItem() == Item.getItemFromBlock(Blocks.TORCH);
    private static final Predicate<ItemStack> WATER = s -> s.getItem() == Items.WATER_BUCKET;
    private static final Predicate<ItemStack> BUCKET = s -> s.getItem() == Items.BUCKET;
    private static final double REACH_SQ = 4.4 * 4.4;
    private static final int TASK_TIMEOUT = 1200;

    private final MinerJob job;
    private final EntityHelpfulVillager v;
    private final World world;

    /** marker torch this miner works for (saved) */
    BlockPos markerPos;
    /**
     * Last quarry this miner worked (saved). While its marker stands, the miner does not wander off to dig
     * a shaft of its own: it waits for the quarry (paused, full crew, chunk unloaded, finished) in its hall.
     */
    BlockPos holdPos;
    private int exitTicks;
    private BlockPos stepTarget;
    private int stepTicks;
    private int searchCooldown;
    private QuarryTask task;
    private BlockPos spot;
    private int spotTries;
    /** spots tried for the current task that did not work out */
    private final java.util.Set<BlockPos> badSpots = new java.util.HashSet<>();
    private int taskTicks;
    private int supplyCheck = 40;
    private Predicate<ItemStack> fetchWhat;
    private int fetchAmount;
    private int fetchTicks;
    private int torchCooldown;
    /** block between the eyes and the task block, dug first (ore behind the wall) */
    private BlockPos blocker;
    /** ticks without getting closer to the task block (or digging it) */
    private int idleTicks;
    private double bestTaskDist;
    /** ticks spent at a spot trying to stand exactly on it */
    private int nearTicks;
    /** ticks spent walking up to the quarry entry from outside */
    private int approachTicks;

    QuarryWork(MinerJob job, EntityHelpfulVillager v) {
        this.job = job;
        this.v = v;
        this.world = v.world;
    }

    // --- assignment -----------------------------------------------------------------------------------

    TileQuarryMarker marker() {
        if (markerPos == null || !world.isBlockLoaded(markerPos)) return null;
        TileEntity te = world.getTileEntity(markerPos);
        return te instanceof TileQuarryMarker ? (TileQuarryMarker) te : null;
    }

    private boolean inRange(BlockPos p) {
        VillageRecord village = v.village();
        BlockPos c = village != null ? village.center : v.getPosition();
        int r = (village != null ? village.radius : 0) + ModConfig.quarrySearchRange;
        double dx = p.getX() - c.getX(), dz = p.getZ() - c.getZ();
        return dx * dx + dz * dz <= (double) r * r;
    }

    private boolean usable(TileQuarryMarker m) {
        return m != null && !m.isInvalid() && !m.finished && !m.paused && m.accepts(v) && inRange(m.getPos());
    }

    /** The quarry to work now, looking for one every 10 seconds when there is none. */
    private TileQuarryMarker acquire() {
        TileQuarryMarker m = marker();
        if (usable(m)) return m;
        if (m != null) m.release(v);
        // the quarry chunk is just not loaded: keep the assignment for later
        if (markerPos != null && !world.isBlockLoaded(markerPos)) return null;
        markerPos = null;
        task = null;
        if (--searchCooldown > 0) return null;
        searchCooldown = 200;
        TileQuarryMarker best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : QuarrySites.in(world)) {
            if (!world.isBlockLoaded(p)) continue;
            TileEntity te = world.getTileEntity(p);
            if (!(te instanceof TileQuarryMarker)) {
                QuarrySites.remove(world, p);
                continue;
            }
            TileQuarryMarker c = (TileQuarryMarker) te;
            if (!usable(c)) continue;
            // fewer workers first, then nearer
            double d = c.workers() * 100_000.0 + p.distanceSq(v.getPosition());
            if (d < bd) { bd = d; best = c; }
        }
        if (best != null) {
            markerPos = best.getPos();
            holdPos = markerPos;
            best.heartbeat(v);
            job.climbOut();
        }
        return best;
    }

    boolean assigned() {
        return marker() != null;
    }

    /** Standing inside the pit columns (used for fall damage and for leaving the pit). */
    boolean inPit() {
        TileQuarryMarker m = marker();
        return m != null && m.area().inColumn(new BlockPos(v)) && v.posY <= m.area().top + 1;
    }

    /** The block lies in the pit (or the cleared hill above it) of this miner's quarry. */
    boolean areaContains(BlockPos p) {
        TileQuarryMarker m = marker();
        if (m == null && holdPos != null && world.isBlockLoaded(holdPos)) {
            TileEntity te = world.getTileEntity(holdPos);
            if (te instanceof TileQuarryMarker) m = (TileQuarryMarker) te;
        }
        return m != null && m.area().contains(p);
    }

    boolean discardsJunk() {
        TileQuarryMarker m = marker();
        return m != null && m.discardJunk;
    }

    // --- per tick -------------------------------------------------------------------------------------

    /** One tick of quarry work; false when there is no quarry for this miner (it then digs its own shaft). */
    boolean tick() {
        TileQuarryMarker m = acquire();
        if (m == null) return hold();
        holdPos = m.getPos();
        if (hazard(m)) return true;
        m.heartbeat(v);
        if (supplies(m)) {
            // off for torches, a bucket or the chest: the block it had is free for the others meanwhile
            m.dropTask(v);
            return true;
        }
        QuarryTask t = m.nextTask(v, occupied(m));
        if (t == null) {
            if (m.finished) {
                // out by the stairs; the marker still stands, so hold() keeps the miner from digging elsewhere
                if (!exitPit()) return true;
                markerPos = null;
                return hold();
            }
            job.status = "quarry wait " + m.getPos() + " layer " + m.currentLayer();
            idle(m);
            return true;
        }
        if (!t.equals(task)) {
            task = t;
            spot = null;
            spotTries = 0;
            badSpots.clear();
            taskTicks = 0;
            idleTicks = 0;
            nearTicks = 0;
            bestTaskDist = Double.MAX_VALUE;
        }
        if (++taskTicks > TASK_TIMEOUT) {
            // could not get it done in a minute: leave this block alone
            skip(m, t, "timeout");
            task = null;
            return true;
        }
        job.status = "quarry " + t + " layer " + m.currentLayer() + " spot " + spot + " " + job.moveDebug();
        lightUp(m);
        if (taskTicks % 200 == 0) {
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} slow {} t={} act={} block={} liquids={} someoneOn={} at {} spot {}",
                    v.getEntityId(), t, taskTicks, canActOn(m, t), world.getBlockState(t.pos), DigSafety.liquidNeighbors(world, t.pos),
                    someoneOn(t.pos), v.getPositionVector(), spot);
        }
        if (canActOn(m, t)) {
            idleTicks = 0;
            act(m, t);
            return true;
        }
        double d = v.getDistanceSqToCenter(t.pos);
        if (d < bestTaskDist - 1.0) {
            bestTaskDist = d;
            idleTicks = 0;
        } else if (++idleTicks > 600) {
            // half a minute without getting any closer (walking circles, a wall it may not dig): next block
            skip(m, t, "no progress");
            task = null;
            return true;
        }
        moveNear(m, t.pos);
        return true;
    }

    /** Leaving for the night, the chest or a craft order: off the worker list (walking out is exitPit). */
    void leave() {
        TileQuarryMarker m = marker();
        task = null;
        spot = null;
        if (m != null) m.release(v);
    }

    /**
     * The quarry this miner belongs to is not workable right now but its marker still stands: rest in the
     * hall and wait instead of digging a shaft of its own. False once the marker is gone.
     */
    private boolean hold() {
        if (holdPos == null) return false;
        if (world.isBlockLoaded(holdPos)) {
            TileEntity te = world.getTileEntity(holdPos);
            if (!(te instanceof TileQuarryMarker)) {
                holdPos = null;
                return false;
            }
            TileQuarryMarker m = (TileQuarryMarker) te;
            // standing in a pit that cannot be worked (paused, crew full): walk out first
            if (m.area().inColumn(new BlockPos(v)) && v.posY < m.area().ground) {
                job.status = "quarry hold: climbing out " + job.moveDebug();
                if (++exitTicks > 1200) {
                    // flooded or broken staircase: a minute of trying is enough
                    teleport(safeNear(m.area().entry(), m.area().entry()));
                    exitTicks = 0;
                    return true;
                }
                stairWalk(m.area(), m.area().ground + 1);
                return true;
            }
            job.status = "quarry hold " + holdPos + (m.finished ? " finished" : m.paused ? " paused" : " full");
        } else {
            job.status = "quarry hold " + holdPos + " unloaded";
        }
        GuildHall hall = v.hall();
        if (hall != null) job.rest(hall);
        else job.clearMove();
        return true;
    }

    /**
     * Gets out of the pit by the staircase (no more popping out at the top). True once out; a miner that
     * cannot make it in a minute is put at the entry after all.
     */
    boolean exitPit() {
        TileQuarryMarker m = marker();
        if (m == null && holdPos != null && world.isBlockLoaded(holdPos)) {
            TileEntity te = world.getTileEntity(holdPos);
            if (te instanceof TileQuarryMarker) m = (TileQuarryMarker) te;
        }
        if (m == null) { exitTicks = 0; return true; }
        QuarryArea a = m.area();
        if (!a.inColumn(new BlockPos(v)) || v.posY >= a.ground + 0.5) {
            exitTicks = 0;
            leave();
            return true;
        }
        task = null;
        spot = null;
        if (++exitTicks > 1200) {
            teleport(safeNear(a.entry(), a.entry()));
            exitTicks = 0;
            leave();
            return true;
        }
        stairWalk(a, a.ground + 1);
        return false;
    }

    /**
     * Water running down the staircase (a spring in the wall, a source left after quenching lava): nobody
     * climbs against that current. While wading, the miner plugs every source it can reach. True if it
     * spent this tick on it.
     */
    private boolean dryStairs(QuarryArea a) {
        if (!v.isInWater() || v.ticksExisted % 4 != 0) return false;
        TileQuarryMarker m = marker();
        if (m == null && holdPos != null && world.getTileEntity(holdPos) instanceof TileQuarryMarker) m = (TileQuarryMarker) world.getTileEntity(holdPos);
        if (m == null) return false;
        BlockPos here = new BlockPos(v);
        BlockPos best = null;
        double bd = REACH_SQ;
        for (BlockPos p : BlockPos.getAllInBoxMutable(here.add(-4, -2, -4), here.add(4, 4, 4))) {
            IBlockState s = world.getBlockState(p);
            if (!DigSafety.isLiquid(s) || DigSafety.isLava(s) || !DigSafety.isSource(world, p)) continue;
            double d = v.getDistanceSq(p.getX() + 0.5, p.getY() + 0.5 - v.getEyeHeight(), p.getZ() + 0.5);
            if (d < bd) { bd = d; best = p.toImmutable(); }
        }
        if (best == null) return false;
        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} plugs water source {}", v.getEntityId(), best);
        seal(m, best);
        return true;
    }

    /** Feet cell, measured from the floor: bobbing in water or mid-jump does not count as a level up. */
    private BlockPos floorFeet() {
        BlockPos feet = new BlockPos(v.posX, v.posY + 0.2, v.posZ);
        for (int i = 0; i < 2 && !v.onGround && !world.getBlockState(feet.down()).getMaterial().blocksMovement(); i++) {
            if (world.getBlockState(feet.down()).getMaterial().isLiquid() || v.motionY > 0) feet = feet.down();
            else break;
        }
        return feet;
    }

    /** Feet exactly on the given cell. */
    private boolean standsAt(BlockPos feet) {
        return Math.abs(v.posX - (feet.getX() + 0.5)) < 0.45 && Math.abs(v.posZ - (feet.getZ() + 0.5)) < 0.45
                && Math.abs(v.posY - feet.getY()) < 0.6;
    }

    /**
     * Walks the staircase to feet level targetY (the surface when targetY is above the pit). The path search
     * plans the stairs like any other way; a teleport is only the very last resort and never in sight of a
     * player. True once the miner is at that level (or out of the pit for the surface).
     */
    private boolean stairWalk(QuarryArea a, int targetY) {
        if (dryStairs(a)) return false;
        BlockPos feet = floorFeet();
        boolean out = !a.inColumn(feet) || feet.getY() > a.ground + 1;
        boolean surface = targetY >= a.ground + 1;
        if (surface ? out : !out && feet.getY() == targetY) return true;
        BlockPos dest = surface ? a.entry() : a.stairAt(targetY - 1).up();
        job.status = "quarry: stairs to " + (surface ? "surface" : "y" + targetY) + " " + job.moveDebug();
        if (job.goTo(dest, 0.9)) return true;
        if (job.stuckFor(1200) && v.unobserved()) teleport(safeNear(dest, dest));
        return false;
    }

    // --- hazards --------------------------------------------------------------------------------------

    /** Lava touching the miner is sealed; fire put out; out of lava at once. True if this tick went on it. */
    private boolean hazard(TileQuarryMarker m) {
        boolean burning = v.isBurning() || v.isInLava();
        if (!burning && v.ticksExisted % 5 != 0) return false;
        List<BlockPos> hot = DigSafety.hotAround(world, v.getEntityBoundingBox(), 1);
        for (BlockPos h : hot) {
            if (DigSafety.isLava(world.getBlockState(h))) seal(m, h);
        }
        if (v.isBurning() && has(WATER)) {
            v.extinguish();
            DigSafety.fizz(world, new BlockPos(v));
        }
        if (v.isInLava() || DigSafety.hotNear(world, v.getEntityBoundingBox(), 0)) {
            emergency();
            return true;
        }
        return false;
    }

    /** Got burned: to the nearest safe spot, or out of the pit. */
    void emergency() {
        TileQuarryMarker m = marker();
        BlockPos here = new BlockPos(v);
        BlockPos to = DigSafety.safeStandSpot(world, here, 4, 3, here, null);
        if (to == null && m != null) to = safeNear(m.area().entry(), m.area().entry());
        if (to != null) forceTeleport(to);
        if (has(WATER)) v.extinguish();
        task = null;
        spot = null;
        if (m != null) m.note("lava");
    }

    /**
     * Deals with one liquid block: lava + water bucket -> obsidian/cobblestone; source + empty bucket ->
     * scooped up; otherwise a filler block goes in its place. False when nothing could be done.
     */
    private boolean seal(TileQuarryMarker m, BlockPos n) {
        IBlockState s = world.getBlockState(n);
        if (!DigSafety.isLiquid(s)) return true;
        boolean lava = DigSafety.isLava(s);
        boolean source = DigSafety.isSource(world, n);
        v.getLookHelper().setLookPosition(n.getX() + 0.5, n.getY() + 0.5, n.getZ() + 0.5, 30F, 30F);
        v.swing();
        if (lava) {
            if (has(WATER)) {
                DigSafety.quench(world, n);
                return true;
            }
            if (source && s.getMaterial() == Material.LAVA && swapOne(BUCKET, new ItemStack(Items.LAVA_BUCKET))) {
                world.setBlockToAir(n);
                world.playSound(null, n, SoundEvents.ITEM_BUCKET_FILL_LAVA, SoundCategory.NEUTRAL, 1F, 1F);
                return true;
            }
        } else if (source && s.getMaterial() == Material.WATER && swapOne(BUCKET, new ItemStack(Items.WATER_BUCKET))) {
            world.setBlockToAir(n);
            world.playSound(null, n, SoundEvents.ITEM_BUCKET_FILL, SoundCategory.NEUTRAL, 1F, 1F);
            return true;
        }
        if (job.placeFiller(n)) {
            if (lava) DigSafety.fizz(world, n);
            return true;
        }
        m.note(lava ? "no_filler_lava" : "no_filler");
        return false;
    }

    // --- supplies -------------------------------------------------------------------------------------

    private boolean has(Predicate<ItemStack> p) {
        return v.inventory.find(p) >= 0;
    }

    private boolean swapOne(Predicate<ItemStack> what, ItemStack into) {
        int slot = v.inventory.find(what);
        if (slot < 0) return false;
        v.inventory.decrStackSize(slot, 1);
        v.inventory.addOrDrop(into);
        return true;
    }

    /** Fetches torches and a bucket from the village chests; orders torches when there are none. */
    private boolean supplies(TileQuarryMarker m) {
        if (fetchWhat != null) {
            job.status = "quarry: fetching supplies " + job.moveDebug();
            if (!exitPit()) return true;
            boolean got = job.fetchSupply(fetchWhat, fetchAmount, false);
            // a minute, or the chest cannot be reached: back to work without it
            if (got || --fetchTicks <= 0 || job.stuckFor(100)) {
                if (!got && fetchWhat == MinerJob.SHOVEL) job.shovelTripFailed();
                fetchWhat = null;
            }
            return true;
        }
        // a shovel waiting at home comes first: half the pit is dirt and gravel
        if (job.shovelWaiting()) return startFetch(MinerJob.SHOVEL, 1);
        if (--supplyCheck > 0) return false;
        supplyCheck = 400;
        VillageRecord village = v.village();
        GuildHall hall = v.hall();
        if (village == null || hall == null) return false;
        int torches = v.inventory.count(TORCH);
        if (torches < 8) {
            if (village.findInChests(world, TORCH, hall, v.getPosition()) != null) return startFetch(TORCH, 32);
            orderTorches(village);
            if (torches == 0) m.note("no_torches");
        }
        if (!has(WATER) && !has(BUCKET)) {
            if (village.findInChests(world, WATER, hall, v.getPosition()) != null) return startFetch(WATER, 1);
            if (village.findInChests(world, BUCKET, hall, v.getPosition()) != null) return startFetch(BUCKET, 1);
        }
        return false;
    }

    private boolean startFetch(Predicate<ItemStack> what, int amount) {
        fetchWhat = what;
        fetchAmount = amount;
        fetchTicks = 1200;
        return true;
    }

    /** One torch order at a time, placed with this miner itself (it crafts them in its hall, even by day). */
    private void orderTorches(VillageRecord village) {
        ItemStack torch = new ItemStack(Blocks.TORCH, 16);
        // a village crafter makes them (delivered to the miners' hall chest); else the miner itself
        java.util.UUID crafter = village.crafterFor(world, torch, v);
        if (crafter == null && !v.canCraft(torch)) return;
        for (CraftOrder o : village.queue) {
            if (o.forProfession == Profession.MINER && !o.byPlayer() && InventoryUtil.same(o.item, torch)
                    && (o.assignee == null || o.assignee.equals(crafter) || v.getUniqueID().equals(o.assignee))) return;
        }
        for (CraftOrder o : village.active) {
            if (o.forProfession == Profession.MINER && !o.byPlayer() && InventoryUtil.same(o.item, torch)) return;
        }
        village.addOrder(new CraftOrder(torch, v.getDisplayName().getUnformattedText(), null, Profession.MINER)
                .assignTo(crafter != null ? crafter : v.getUniqueID()));
    }

    // --- moving ---------------------------------------------------------------------------------------

    private boolean canActOn(TileQuarryMarker m, QuarryTask t) {
        BlockPos p = t.pos;
        blocker = null;
        double dx = p.getX() + 0.5 - v.posX, dy = p.getY() + 0.5 - (v.posY + v.getEyeHeight()), dz = p.getZ() + 0.5 - v.posZ;
        if (dx * dx + dy * dy + dz * dz > REACH_SQ) return false;
        // never dig the block under one's own feet, never put a block where one stands
        BlockPos under = new BlockPos(v.posX, v.posY - 0.5, v.posZ);
        if (t.type != QuarryTask.Type.FILL && t.type != QuarryTask.Type.TORCH && under.equals(p)) return false;
        boolean places = t.type == QuarryTask.Type.FILL || t.type == QuarryTask.Type.REPLACE;
        if (places && v.getEntityBoundingBox().intersects(new AxisAlignedBB(p))) return false;
        if (t.type == QuarryTask.Type.ORE || t.type == QuarryTask.Type.DIG) {
            // like a player: only what it can see. Ore a block behind the wall: the wall block goes first
            BlockPos b = com.electrifiedded.archaiclib.ai.TerrainAssist.sightBlocker(v, p);
            if (b != null) {
                if (!mayTunnel(m, b, t.pos)) return false;
                blocker = b;
            }
        }
        return true;
    }

    /**
     * Whether the block in the way of {@code target} may be dug to get at it: plain terrain of the pit wall
     * (never a stair, a floor someone stands on, the floor of the layers still to come, or anything built).
     */
    private boolean mayTunnel(TileQuarryMarker m, BlockPos b, BlockPos target) {
        QuarryArea a = m.area();
        IBlockState s = world.getBlockState(b);
        if (s.getBlockHardness(world, b) < 0 || s.getBlock().hasTileEntity(s) || DigSafety.isLiquid(s)) return false;
        if (a.isStair(b) || someoneOn(b) || b.equals(new BlockPos(v.posX, v.posY - 0.5, v.posZ))) return false;
        if (a.inColumn(b)) return b.getY() >= m.currentLayer() || b.getY() >= target.getY();
        // out in the wall: within the ore reach of the pit and natural (no tunnels through a cellar)
        if (Math.abs(b.getX() - target.getX()) + Math.abs(b.getY() - target.getY()) + Math.abs(b.getZ() - target.getZ()) > 3) return false;
        return com.electrifiedded.archaiclib.ai.TerrainAssist.isNaturalTerrain(s) || MinerJob.isOre(s)
                || MinerJob.isFiller(new ItemStack(s.getBlock()));
    }

    /** Digging in the pit to get unstuck: only blocks that are dug anyway, never a stair (null: not in the pit). */
    Boolean mayBreak(BlockPos p) {
        TileQuarryMarker m = areaMarker();
        if (m == null || !m.area().contains(p)) return null;
        QuarryArea a = m.area();
        if (a.isStair(p) || someoneOn(p) || p.equals(new BlockPos(v.posX, v.posY - 0.5, v.posZ))) return false;
        return p.getY() >= m.currentLayer();
    }

    /** Placing in the pit to get unstuck: stair repairs, and pillars/bridges below the working layer (null: not in the pit). */
    Boolean mayPlace(BlockPos p) {
        TileQuarryMarker m = areaMarker();
        if (m == null || !m.area().contains(p)) return null;
        return m.area().isStair(p) || p.getY() < m.currentLayer();
    }

    /** The quarry this miner works or waits for. */
    private TileQuarryMarker areaMarker() {
        TileQuarryMarker m = marker();
        if (m == null && holdPos != null && world.isBlockLoaded(holdPos)) {
            TileEntity te = world.getTileEntity(holdPos);
            if (te instanceof TileQuarryMarker) m = (TileQuarryMarker) te;
        }
        return m;
    }

    private void moveNear(TileQuarryMarker m, BlockPos target) {
        QuarryArea a = m.area();
        // got there but still cannot reach the block: first step exactly onto the spot, then try another place
        if (spot != null && v.isNear(spot, 0.9)) {
            if (!standsAt(spot) && ++nearTicks < 30) {
                job.clearMove();
                v.getMoveHelper().setMoveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0.5D);
                return;
            }
            nearTicks = 0;
            badSpots.add(spot);
            spotTries++;
            spot = null;
        }
        if (spot == null || !DigSafety.isSafeToStand(world, spot)) {
            spot = spotTries > 8 ? null : pickSpot(m, target);
            if (spot == null) {
                // nowhere safe to work from
                if (++spotTries > 8) {
                    skip(m, task, "no spot");
                    task = null;
                }
                return;
            }
        }
        int fy = floorFeet().getY();
        if (a.inColumn(new BlockPos(v)) && fy < m.currentLayer() && v.onGround) {
            // fell through the floor (cave, ore hole): straight back up, pillaring if needed
            job.status = "quarry: out of hole " + job.moveDebug();
            if (job.goTo(spot, 0.8)) return;
            if (job.stuckFor(160)) teleport(safeNear(spot, spot));
            return;
        }
        // another level: down (or up) the staircase on foot; the pathfinder only for the last few blocks
        int level = Math.max(spot.getY(), m.currentLayer() + 1);
        boolean outside = !a.inColumn(new BlockPos(v)) || v.posY > a.ground + 1.5;
        boolean far = outside ? spot.getY() < a.ground - 1 : Math.abs(level - fy) >= 2;
        if (far && !stairWalk(a, Math.min(level, a.ground + 1))) return;
        if (job.goTo(spot, 0.8)) return;
        if (job.stuckFor(240)) teleport(spot);
    }

    private BlockPos pickSpot(TileQuarryMarker m, BlockPos target) {
        QuarryArea a = m.area();
        AxisAlignedBB zone = a.bounds().grow(2, 3, 2);
        List<EntityHelpfulVillager> crowd = world.getEntitiesWithinAABB(EntityHelpfulVillager.class, zone, o -> o != v);
        return DigSafety.safeStandSpot(world, target, 3, 3, new BlockPos(v), p -> {
            if (p.down().equals(target) || p.equals(target) || p.up().equals(target) || badSpots.contains(p)) return false;
            double dx = target.getX() - p.getX(), dy = target.getY() + 0.5 - (p.getY() + 1.6), dz = target.getZ() - p.getZ();
            if (dx * dx + dy * dy + dz * dz > REACH_SQ - 2.5) return false;
            if (!zone.contains(new net.minecraft.util.math.Vec3d(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5))) return false;
            // never below the floor being worked (holes and caves under it), never out in the wall
            if (p.getY() < m.currentLayer() || !a.inColumn(p)) return false;
            // the block can be seen from there, or only diggable wall is in the way
            BlockPos bl = com.electrifiedded.archaiclib.ai.TerrainAssist.sightBlocker(world,
                    new net.minecraft.util.math.Vec3d(p.getX() + 0.5, p.getY() + v.getEyeHeight(), p.getZ() + 0.5), target);
            if (bl != null && !mayTunnel(m, bl, target)) return false;
            for (EntityHelpfulVillager o : crowd) {
                if (o.getDistanceSq(p.getX() + 0.5, p.getY(), p.getZ() + 0.5) < 2.0) return false;
            }
            return true;
        });
    }

    private BlockPos safeNear(BlockPos around, BlockPos prefer) {
        if (DigSafety.isSafeToStand(world, around)) return around;
        BlockPos s = DigSafety.safeStandSpot(world, around, 3, 3, prefer, null);
        return s != null ? s : around;
    }

    private void teleport(BlockPos feet) {
        if (!v.unobserved()) return; // in sight of a player: keep walking (or waiting) instead
        forceTeleport(feet);
    }

    private void forceTeleport(BlockPos feet) {
        if (feet == null) return;
        job.clearMove();
        AxisAlignedBB to = v.getEntityBoundingBox().offset(feet.getX() + 0.5 - v.posX, feet.getY() - v.posY, feet.getZ() + 0.5 - v.posZ);
        if (!world.getCollisionBoxes(v, to).isEmpty()) return;
        v.fallDistance = 0;
        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} teleport {} -> {}", v.getEntityId(), v.getPosition(), feet);
        v.setPositionAndUpdate(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
    }

    private BlockPos waitSpot;

    private void idle(TileQuarryMarker m) {
        // the rest of the layer is taken by the others: wait out of their way, never on a block still to be dug
        QuarryArea a = m.area();
        task = null;
        BlockPos under = new BlockPos(v.posX, v.posY - 0.5, v.posZ);
        // standing on the last block(s) of the layer at the rim: step aside, or both miners wait forever
        if ((!inPit() || v.posY >= a.ground) && waitSpot == null && !m.isPending(under)) {
            job.goTo(a.entry(), 2.5);
            return;
        }
        if (waitSpot == null && !m.isPending(under)) {
            job.clearMove();
            return;
        }
        if (waitSpot == null || !DigSafety.isSafeToStand(world, waitSpot) || m.isPending(waitSpot.down())) {
            waitSpot = DigSafety.safeStandSpot(world, new BlockPos(v), 4, 2, new BlockPos(v),
                    p -> !m.isPending(p.down()) && (a.inColumn(p) || p.getY() >= a.ground));
            if (waitSpot == null) return;
        }
        if (job.goTo(waitSpot, 0.7) || job.stuckFor(200)) {
            if (!v.isNear(waitSpot, 0.9)) teleport(waitSpot);
            waitSpot = null;
        }
    }

    // --- doing ----------------------------------------------------------------------------------------

    private void act(TileQuarryMarker m, QuarryTask t) {
        BlockPos p = t.pos;
        IBlockState s = world.getBlockState(p);
        job.clearMove();
        switch (t.type) {
            case REPLACE: {
                if (!MinerJob.isOre(s)) { m.done(v, t); task = null; return; }
                if (v.inventory.find(MinerJob::isFiller) < 0) {
                    // no cobble or dirt to put back: the ore stays part of the stair for now
                    m.note("no_filler");
                    skip(m, t, "ore stair, no filler");
                    task = null;
                    return;
                }
            }
            // fall through: mined like any block, then patched
            case ORE:
            case DIG: {
                if (DigSafety.isLiquid(s)) {
                    if (!seal(m, p)) { skip(m, t, "liquid"); task = null; }
                    return;
                }
                // whatever would pour into the hole gets sealed first (also below: no stepping into lava)
                for (BlockPos n : DigSafety.liquidNeighbors(world, p)) {
                    if (!seal(m, n)) { skip(m, t, "liquid next"); task = null; }
                    return;
                }
                if (blocker != null) {
                    // the wall between the eyes and the ore: through it first (liquids behind it sealed first)
                    for (BlockPos n : DigSafety.liquidNeighbors(world, blocker)) {
                        if (!seal(m, n)) { skip(m, t, "liquid behind wall"); task = null; }
                        return;
                    }
                    job.status = "quarry: through wall " + blocker + " to " + t;
                    if (job.dig(blocker)) v.setPickupRadius(3);
                    return;
                }
                if (someoneOn(p)) return;
                ItemStack tool = v.getHeldItemMainhand();
                if (!DigSafety.canHarvest(s, tool) && MinerJob.isOre(s)) {
                    // ore the pickaxe cannot take: left standing for a better tool or the player
                    m.note("better_pick");
                    com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} skips {} (weak pick)", v.getEntityId(), t);
                    m.skip(v, t, false);
                    task = null;
                    return;
                }
                if (job.dig(p)) {
                    if (t.type == QuarryTask.Type.REPLACE) job.placeFiller(p);
                    m.done(v, t);
                    task = null;
                    v.setPickupRadius(3);
                }
                return;
            }
            case FILL: {
                boolean replaceable = s.getBlock().isReplaceable(world, p);
                if (!s.getBlock().isAir(s, world, p) && !DigSafety.isLiquid(s) && !replaceable) {
                    // sand or gravel on the stairs: out with it, then a solid block in
                    job.dig(p);
                    return;
                }
                if (!job.placeFiller(p)) {
                    m.note("no_filler");
                    skip(m, t, "no filler");
                } else {
                    m.done(v, t);
                }
                task = null;
                return;
            }
            case TORCH: {
                EnumFacing f = m.wallFacing(m.area(), p);
                if (f != null && placeTorch(p, f)) v.swing();
                m.done(v, t);
                task = null;
                return;
            }
            default:
        }
    }

    private void skip(TileQuarryMarker m, QuarryTask t, String why) {
        if (t == null) return;
        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[quarry] {} skips {} ({}) at {}", v.getEntityId(), t, why, v.getPosition());
        m.skip(v, t);
    }

    /** Blocks other villagers in the pit stand on (their centre is above them). */
    private java.util.Set<BlockPos> occupied(TileQuarryMarker m) {
        java.util.Set<BlockPos> out = new java.util.HashSet<>();
        for (EntityHelpfulVillager o : world.getEntitiesWithinAABB(EntityHelpfulVillager.class, m.area().bounds().grow(1), o -> o != v)) {
            out.add(new BlockPos(o.posX, o.posY - 0.5, o.posZ));
        }
        return out;
    }

    /** Another villager stands on this block (its centre is above it: taking the block would drop it). */
    private boolean someoneOn(BlockPos p) {
        AxisAlignedBB above = new AxisAlignedBB(p.up()).grow(0.3, 0, 0.3);
        for (EntityHelpfulVillager o : world.getEntitiesWithinAABB(EntityHelpfulVillager.class, above)) {
            if (o != v && new BlockPos(o.posX, o.posY - 0.5, o.posZ).equals(p)) return true;
        }
        return false;
    }

    private boolean placeTorch(BlockPos at, EnumFacing facing) {
        int slot = v.inventory.find(TORCH);
        if (slot < 0 || !world.isAirBlock(at)) return false;
        world.setBlockState(at, Blocks.TORCH.getDefaultState().withProperty(BlockTorch.FACING, facing));
        v.inventory.decrStackSize(slot, 1);
        return true;
    }

    /** A torch on the pit floor wherever it is dark (by block light: the pit is open to the sky by day). */
    private void lightUp(TileQuarryMarker m) {
        if (--torchCooldown > 0) return;
        torchCooldown = 40;
        QuarryArea a = m.area();
        BlockPos feet = new BlockPos(v);
        if (!a.inColumn(feet) || feet.getY() > a.ground || feet.getY() != m.currentLayer()) return;
        if (world.getLightFor(EnumSkyBlock.BLOCK, feet) >= 8) return;
        if (!world.isAirBlock(feet) || !world.isSideSolid(feet.down(), EnumFacing.UP) || a.isStair(feet.down())) return;
        if (placeTorch(feet, EnumFacing.UP)) v.swing();
    }
}
