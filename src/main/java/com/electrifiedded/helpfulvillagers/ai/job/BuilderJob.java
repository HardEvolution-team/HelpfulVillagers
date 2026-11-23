package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.archaiclib.storage.StorageAccess;
import com.electrifiedded.archaiclib.storage.StorageAnimator;
import com.electrifiedded.archaiclib.structure.BlockItems;
import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.ModConfig;
import com.electrifiedded.helpfulvillagers.block.TileBuildMarker;
import com.electrifiedded.helpfulvillagers.build.BuildSites;
import com.electrifiedded.helpfulvillagers.build.BuildTask;
import com.electrifiedded.helpfulvillagers.craft.CraftOrder;
import com.electrifiedded.helpfulvillagers.craft.CraftPlan;
import com.electrifiedded.helpfulvillagers.craft.CraftPlanner;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import com.electrifiedded.helpfulvillagers.entity.VillagerInventory;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.InventoryUtil;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.SoundType;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.Item;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemPickaxe;
import net.minecraft.item.ItemSpade;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Builds what a builder's marker shows. During the day the builder takes the nearest marker its village can
 * reach, then, block after block: clears the site (top down, drops go into its bag), lays the foundation and the
 * walls bottom-up, hangs torches and doors, pours water, and takes its scaffolding down at the end.
 * <p>
 * Materials come from the village chests; what is not there it crafts itself (planks, stairs, doors, glass...)
 * or orders from the village crafters; raw materials nobody can make (cobblestone, logs, sand) are shown as
 * missing on the marker. Shovel in hand for paths and dirt, pickaxe, axe and hoe in the bag.
 * <p>
 * Getting around like a player: a block too high to reach gets a pillar of dirt or cobblestone to stand on
 * (temporary scaffolding, dug out again afterwards); out of a pit (a well shaft, a cellar) it climbs ladders it
 * hangs on the wall, taking the lower rungs back as it climbs.
 */
public class BuilderJob extends WorkerJob {

    private static final double REACH = 4.4;
    private static final Predicate<ItemStack> SHOVEL = s -> s.getItem() instanceof ItemSpade;
    private static final Predicate<ItemStack> HOE = s -> s.getItem() instanceof ItemHoe;
    private static final Predicate<ItemStack> PICKAXE = s -> s.getItem() instanceof ItemPickaxe;
    private static final Predicate<ItemStack> LADDER = s -> s.getItem() == Item.getItemFromBlock(Blocks.LADDER);
    private static final Predicate<ItemStack> WATER = s -> s.getItem() == Items.WATER_BUCKET;
    private static final Predicate<ItemStack> BUCKET = s -> s.getItem() == Items.BUCKET;

    /** marker this builder works for (saved) */
    BlockPos markerPos;
    private int searchCooldown;

    private BuildTask task;
    private int taskTicks;
    private BlockPos spot;
    private final Set<BlockPos> badSpots = new HashSet<>();
    private int collisionWait;

    // supplies
    private int supplyCheck = 20;
    private List<ItemStack> fetchList;
    private BlockPos fetchChest;
    private int fetchTicks;
    private final Set<BlockPos> fetchTried = new HashSet<>();
    private BlockPos waterSource;

    // scaffolding and ladders
    private BlockPos pillarBase;
    private int pillarFeetY;
    private BlockPos pillarCell;
    private int pillarTicks;
    private int pillarJumps, pillarJumpY = Integer.MIN_VALUE;
    private int climbTicks;

    BuilderJob(EntityHelpfulVillager v) {
        super(v);
    }

    // --- the site -------------------------------------------------------------------------------------

    TileBuildMarker marker() {
        if (markerPos == null || !world.isBlockLoaded(markerPos)) return null;
        TileEntity te = world.getTileEntity(markerPos);
        return te instanceof TileBuildMarker ? (TileBuildMarker) te : null;
    }

    private boolean inRange(BlockPos p) {
        VillageRecord village = v.village();
        BlockPos c = village != null ? village.center : v.getPosition();
        int r = (village != null ? village.radius : 0) + ModConfig.buildSearchRange;
        double dx = p.getX() - c.getX(), dz = p.getZ() - c.getZ();
        return dx * dx + dz * dz <= (double) r * r;
    }

    private boolean usable(TileBuildMarker m) {
        return m != null && !m.isInvalid() && !m.finished && !m.paused && m.accepts(v) && inRange(m.getPos());
    }

    private TileBuildMarker acquire() {
        TileBuildMarker m = marker();
        if (usable(m)) return m;
        if (m != null) m.release(v);
        if (markerPos != null) leaveSite();
        markerPos = null;
        if (--searchCooldown > 0) return null;
        searchCooldown = 200;
        TileBuildMarker best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : BuildSites.in(world)) {
            TileEntity te = world.getTileEntity(p);
            if (!(te instanceof TileBuildMarker)) continue;
            TileBuildMarker c = (TileBuildMarker) te;
            if (!usable(c) || !c.hasTasks()) continue;
            // a site with builders already gets more only when nothing else waits
            double d = v.getDistanceSq(p) + c.workerNames.size() * 4096;
            if (d < bd) { bd = d; best = c; }
        }
        if (best != null) {
            markerPos = best.getPos();
            best.heartbeat(v);
            HelpfulVillagers.LOG.debug("[build] {} takes site {}", v.getEntityId(), markerPos);
        }
        return best;
    }

    private void leaveSite() {
        task = null;
        spot = null;
        pillarBase = null;
        fetchList = null;
    }

    @Override
    public void stop() {
        TileBuildMarker m = marker();
        if (m != null) m.release(v);
        super.stop();
    }

    private boolean atSite() {
        TileBuildMarker m = marker();
        return m != null && m.siteBounds().grow(3).contains(v.getPositionVector());
    }

    @Override
    public boolean softLanding() {
        return atSite();
    }

    /** Never digs through what it built; on the way out only natural ground outside the site. */
    @Override
    protected boolean mayBreakInWay(BlockPos p) {
        TileBuildMarker m = marker();
        if (m != null && m.siteBounds().contains(new net.minecraft.util.math.Vec3d(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5))) {
            if (m.isFinishedBlock(p) || m.isScaffold(p)) return false;
            IBlockState w = m.wantedAt(p);
            return w != null && BlockItems.isAir(w) && super.mayBreakInWay(p);
        }
        return super.mayBreakInWay(p);
    }

    @Override
    protected boolean mayPlaceInWay(BlockPos p) {
        TileBuildMarker m = marker();
        return m == null || !inSite(m, p) || scaffoldOk(p);
    }

    private static boolean inSite(TileBuildMarker m, BlockPos p) {
        return m.siteBounds().contains(new net.minecraft.util.math.Vec3d(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5));
    }

    /**
     * Inside the site the path may put up scaffolding (steps, pillars, bridges to the roof) wherever the
     * building stays air: the block is booked as scaffold, never dug for a path, and taken down at the end.
     * That is how the roof is reached - before, every stand spot on the wall tops was "no path".
     */
    @Override
    protected boolean scaffoldOk(BlockPos p) {
        TileBuildMarker m = marker();
        if (m == null || m.isPathMode() || !inSite(m, p)) return false;
        IBlockState w = m.wantedAt(p);
        if (w != null && !BlockItems.isAir(w)) return false;
        IBlockState above = m.wantedAt(p.up());
        // not right under a door or anything hanging from the block above
        if (above != null && !BlockItems.isAir(above) && BlockItems.phase(above) != BlockItems.Phase.SOLID) return false;
        return !isWantedLiquid(m, p);
    }

    @Override
    protected void onHelperPlaced(BlockPos p) {
        TileBuildMarker m = marker();
        if (m != null && inSite(m, p)) m.addScaffold(p);
    }

    /** Scaffolding from the bag: dirt first, cobblestone only what the blueprint does not need. */
    @Override
    protected boolean placeFromBag(BlockPos p) {
        TileBuildMarker m = marker();
        int slot = v.inventory.find(s -> s.getItem() == Item.getItemFromBlock(Blocks.DIRT));
        if (slot < 0 && (m == null || spareFiller(m) > 0)) slot = v.inventory.find(BuilderJob::isFillerStack);
        if (slot < 0) return false;
        ItemStack fill = v.inventory.getStackInSlot(slot);
        IBlockState state = ((net.minecraft.item.ItemBlock) fill.getItem()).getBlock().getStateFromMeta(fill.getMetadata());
        world.setBlockState(p, state);
        world.playSound(null, p, state.getBlock().getSoundType(state, world, p, v).getPlaceSound(), SoundCategory.BLOCKS, 1.0F, 0.8F);
        v.inventory.decrStackSize(slot, 1);
        v.swing();
        return true;
    }

    // --- bag ------------------------------------------------------------------------------------------

    private static boolean isFillerStack(ItemStack s) {
        return MinerJob.isFiller(s);
    }

    @Override
    protected int keep(ItemStack stack) {
        Item i = stack.getItem();
        Profession p = profession();
        if (p.isTool(stack) || p.isSecondaryTool(stack)) return 1;
        if (WATER.test(stack) || BUCKET.test(stack)) return 2;
        int need = 0;
        TileBuildMarker m = marker();
        if (m != null && !m.finished) {
            for (ItemStack n : m.needs()) if (BlockItems.fits(stack, n)) need += n.getCount();
            if (isFillerStack(stack)) need += Math.min(m.fillerNeed(), 128);
            if (i == Item.getItemFromBlock(Blocks.COBBLESTONE) || i == Item.getItemFromBlock(Blocks.DIRT)) need = Math.max(need, 24);
        }
        return need;
    }

    @Override
    protected boolean discardJunkWhenFull() {
        boolean removed = false;
        for (int i = 0; i < VillagerInventory.MAIN; i++) {
            ItemStack s = v.inventory.getStackInSlot(i);
            if (s.isEmpty() || !MinerJob.isJunk(s) || keep(s) >= v.inventory.count(x -> x.getItem() == s.getItem())) continue;
            v.inventory.setInventorySlotContents(i, ItemStack.EMPTY);
            removed = true;
        }
        if (removed) v.inventory.markDirty();
        return removed;
    }

    private boolean has(Predicate<ItemStack> p) {
        return v.inventory.find(p) >= 0 || p.test(v.getHeldItemMainhand());
    }

    /**
     * Exactly the blueprint's item: dirt in the bag is no cobblestone wall (it used to count as one, so the
     * builder thought it had the cobble, never fetched it and stood "waiting for materials" next to a full chest).
     */
    private int bagCount(ItemStack need) {
        return v.inventory.count(s -> BlockItems.fits(s, need));
    }

    /** Filler blocks in the bag that are not set aside for blueprint cobblestone. */
    private int spareFiller(TileBuildMarker m) {
        int cobbleNeed = 0;
        for (ItemStack n : m.needs()) if (n.getItem() == Item.getItemFromBlock(Blocks.COBBLESTONE)) cobbleNeed += n.getCount();
        int cobble = v.inventory.count(s -> s.getItem() == Item.getItemFromBlock(Blocks.COBBLESTONE));
        return v.inventory.count(BuilderJob::isFillerStack) - Math.min(cobble, cobbleNeed);
    }

    /** Whether the builder can do this block with what it carries. */
    private boolean canDo(BuildTask t) {
        switch (t.type) {
            case DIG:
            case SCAFFOLD:
                return true;
            case PATH:
                return has(SHOVEL);
            case LIQUID:
                return has(WATER) || has(BUCKET);
            case FOUNDATION:
                return v.inventory.find(BuilderJob::isFillerStack) >= 0;
            default:
                if (!t.needsItem()) {
                    // turning dirt into farmland or a path
                    if (t.state.getBlock() == Blocks.FARMLAND) return has(HOE);
                    if (t.state.getBlock() == Blocks.GRASS_PATH) return has(SHOVEL);
                    return true;
                }
                return v.inventory.find(s -> BlockItems.fits(s, t.item)) >= 0 && bagCount(t.item) >= t.item.getCount();
        }
    }

    // --- day ------------------------------------------------------------------------------------------

    /** Own queued orders for things the bag already holds enough of are dropped before the craft check picks them. */
    @Override
    public void tick() {
        VillageRecord village = v.village();
        TileBuildMarker m = marker();
        if (village != null && m != null && v.craftTask == null && v.ticksExisted % 20 == 0) {
            List<ItemStack> needs = m.needs();
            village.queue.removeIf(o -> {
                if (o.byPlayer() || !v.getUniqueID().equals(o.assignee) || o.forProfession != Profession.BUILDER) return false;
                int need = 0;
                for (ItemStack n : needs) if (BlockItems.fits(o.item, n)) need += n.getCount();
                return bagCount(o.item) >= need;
            });
        }
        super.tick();
    }

    @Override
    protected boolean leaveWorksite() {
        return getDown();
    }

    @Override
    protected void storeAndRest() {
        if (!getDown()) { status = "store: getting down"; return; }
        super.storeAndRest();
    }

    @Override
    protected void fetchTool() {
        if (!getDown()) { status = "fetchTool: getting down"; return; }
        super.fetchTool();
    }

    @Override
    protected void work() {
        TileBuildMarker m = acquire();
        if (m == null) {
            if (!getDown()) return;
            status = "no site";
            GuildHall hall = v.hall();
            if (hall != null) rest(hall);
            return;
        }
        m.heartbeat(v);
        if (supplies(m)) return;
        if (task != null && (!m.valid(task) || task.type.phase != m.currentPhase() && task.type != BuildTask.Type.DIG)) {
            m.dropTask(v);
            task = null;
        }
        if (task == null) {
            BuildTask t = m.nextTask(v, this::canDo);
            if (t != null) startTask(t);
        }
        if (task == null) {
            if (gatherFiller(m)) return;
            idleAtSite(m);
            return;
        }
        dirtTarget = null;
        execute(m, task);
    }

    private int spotFails;

    private void startTask(BuildTask t) {
        task = t;
        spotFails = 0;
        taskTicks = 0;
        spot = null;
        badSpots.clear();
        collisionWait = 0;
        pillarBase = null;
        climbTicks = 0;
        aimTask = null;
    }

    /** Nothing it can do right now: get down, look for what is missing, wait near the marker. */
    private void idleAtSite(TileBuildMarker m) {
        if (!getDown()) { status = "site: getting down"; return; }
        if (m.hasTasks()) {
            // work left but nothing it can do: the materials are missing
            supplyCheck = Math.min(supplyCheck, 40);
            status = "site: waiting for materials";
        } else {
            status = "site: nothing to do";
        }
        if (!v.isNear(m.getPos(), 6)) goTo(m.getPos(), 4.0);
    }

    // --- doing one block ------------------------------------------------------------------------------

    private boolean inReach(BlockPos p) {
        double dx = p.getX() + 0.5 - v.posX, dy = p.getY() + 0.5 - (v.posY + v.getEyeHeight()), dz = p.getZ() + 0.5 - v.posZ;
        return dx * dx + dy * dy + dz * dz <= REACH * REACH;
    }

    private BlockPos feet() {
        return new BlockPos(v.posX, v.posY + 0.05, v.posZ);
    }

    private void execute(TileBuildMarker m, BuildTask t) {
        taskTicks++;
        if (taskTicks > 3000) {
            HelpfulVillagers.LOG.debug("[build] {} gives up on {}", v.getEntityId(), t);
            m.skip(v, t);
            task = null;
            return;
        }
        BlockPos under = new BlockPos(v.posX, v.posY - 0.5, v.posZ);
        boolean digsOwnFloor = (t.type == BuildTask.Type.DIG || t.type == BuildTask.Type.SCAFFOLD) && under.equals(t.pos);
        Blueprint.Placement pl = m.isPathMode() ? null : m.placement();
        // water is poured from the rim, never while standing in the shaft it fills
        if (pl != null && (t.type == BuildTask.Type.LIQUID && inPit(m, pl) || inBasin(m) && (v.isInWater() || t.type == BuildTask.Type.LIQUID))) {
            status = "build: out of the pit to pour " + t;
            climbOut(m, pl.groundY());
            return;
        }
        // full buckets first: off to the spring before walking over to the basin
        if (t.type == BuildTask.Type.LIQUID && WATER.test(t.item) && !has(WATER) && has(BUCKET)) {
            if (!getDown()) return;
            fillBucket(m);
            return;
        }
        BlockPos aim = t.type == BuildTask.Type.LIQUID ? pourAim(m, t) : t.pos;
        if (inReach(aim) && (!digsOwnFloor || spotlessFor(t))) {
            status = "build: " + t + " (" + taskTicks + ")";
            clearMove();
            act(m, t);
            return;
        }
        // standing on the scaffold and the next block is further down: down first. A block at the same height
        // or higher is reached from up here (the path walks the wall tops or builds on) - climbing down and up
        // again was the "place under itself, break it, place it" loop
        if (isPillar(m, under) && !inReach(aim) && aim.getY() < v.posY - 1.5) {
            status = "build: down the scaffold";
            descendStep(m);
            return;
        }
        // in a pit and the block is up there: climb out
        if (pl != null && inPit(m, pl) && t.pos.getY() > v.posY + 2) {
            status = "build: climbing out";
            climbOut(m, pl.groundY());
            return;
        }
        if (pillarBase != null) {
            status = "build: scaffold up to " + t;
            if (pillarUp(m, t)) return;
        }
        if (spot != null && isUnreachable(spot)) {
            // the planner already said "no way there": next spot right away, not after 10 seconds
            badSpots.add(spot);
            spot = null;
            spotFails++;
        }
        // three spots in a row out of reach: the block is high up and nothing leads there - scaffold
        if (spot == null && spotFails >= 3 && pillarBase == null && t.pos.getY() > v.posY + 1 && choosePillar(m, t)) {
            spotFails = 0;
            status = "build: scaffold for " + t;
            return;
        }
        if (spot == null) spot = findSpot(m, t, aim, false);
        if (spot == null && digsOwnFloor) spot = findSpot(m, t, aim, true);
        if (spot == null) {
            // nowhere to stand within reach: put up a pillar next to it
            if (t.pos.getY() > v.posY + 1 && choosePillar(m, t)) {
                status = "build: scaffold for " + t;
                return;
            }
            if (taskTicks > 400) {
                m.skip(v, t);
                task = null;
            }
            status = "build: no spot for " + t;
            return;
        }
        status = "build: to " + spot + " for " + t + " " + moveDebug();
        // on a ladder with the spot below: let go of the wall and slide down (pushing toward it climbs up)
        if (v.isOnLadder() && spot.getY() < v.posY - 0.5 && Math.abs(spot.getX() + 0.5 - v.posX) < 2.5 && Math.abs(spot.getZ() + 0.5 - v.posZ) < 2.5) {
            v.getNavigator().clearPath();
            v.getMoveHelper().setMoveTo(v.posX, v.posY, v.posZ, 0.0);
            v.motionX = 0;
            v.motionZ = 0;
            v.motionY = Math.min(v.motionY, -0.15);
            return;
        }
        // a spot deep down in a pit: just drop in
        if (spot.getY() < v.posY - 2.5 && Math.abs(spot.getX() + 0.5 - v.posX) < 2.5 && Math.abs(spot.getZ() + 0.5 - v.posZ) < 2.5 && openDrop(spot)) {
            v.getNavigator().clearPath();
            v.getMoveHelper().setMoveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, speed());
            return;
        }
        if (goTo(spot, 0.6)) {
            if (!inReach(aim)) {
                badSpots.add(spot);
                spot = null;
            }
            return;
        }
        if (stuckFor(200)) {
            badSpots.add(spot);
            spot = null;
            spotFails++;
            clearMove();
        }
        // far too long on the way (walled in, a gap it cannot cross): like the miners, it gets there off screen
        if (taskTicks > 1200 && spot != null && v.getDistanceSq(spot) < 48 * 48 && v.unobserved()) {
            HelpfulVillagers.LOG.debug("[build] {} teleport to {} for {}", v.getEntityId(), spot, t);
            v.getNavigator().clearPath();
            v.setPositionAndUpdate(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
            taskTicks = 900;
        }
    }

    /**
     * Nothing solid between its feet and the spot: it really can just drop in. Standing on the roof right above
     * a spot inside the house, it used to walk into the roof forever ("drop in" through solid blocks).
     */
    private boolean openDrop(BlockPos spot) {
        int feet = (int) Math.floor(v.posY + 0.05);
        for (int y = feet - 1; y > spot.getY(); y--) {
            for (BlockPos c : new BlockPos[] {new BlockPos(v.posX, y, v.posZ), new BlockPos(spot.getX(), y, spot.getZ())}) {
                if (world.getBlockState(c).getMaterial().blocksMovement()) return false;
            }
        }
        return true;
    }

    /** No other spot exists for digging this block (well shaft, single column): digging under its feet is fine. */
    private boolean spotlessFor(BuildTask t) {
        return findSpot(marker(), t, t.pos, false) == null;
    }

    /**
     * Where a bucket is emptied for this liquid block: the block itself, or the top of the open shaft above it
     * (the water runs down; a well is filled from its rim).
     */
    private BlockPos pourAim(TileBuildMarker m, BuildTask t) {
        if (inReach(t.pos)) return t.pos;
        if (aimTask == t && aim != null) return aim;
        BlockPos c = t.pos;
        BlockPos found = t.pos;
        for (int i = 0; i < 16; i++) {
            if (inReach(c) || findSpot(m, t, c, false) != null) { found = c; break; }
            BlockPos u = c.up();
            IBlockState s = world.getBlockState(u);
            if (s.getMaterial().blocksMovement() || BlockItems.isLiquid(s) && s.getMaterial() != t.state.getMaterial()) break;
            c = u;
        }
        aimTask = t;
        aim = found;
        return found;
    }

    private BuildTask aimTask;
    private BlockPos aim;

    /**
     * The nearest cell to stand at with the block within reach: free for the body, a floor under it, not the
     * block itself, not on top of a block it is about to dig (unless {@code onTop}).
     */
    private BlockPos findSpot(TileBuildMarker m, BuildTask t, BlockPos p, boolean onTop) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int dy = -3; dy <= 1; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    q.setPos(p.getX() + dx, p.getY() + dy, p.getZ() + dz);
                    if (q.equals(p) || q.up().equals(p)) continue;
                    if (!onTop && q.down().equals(p)) continue;
                    double ex = p.getX() - q.getX(), ey = p.getY() + 0.5 - (q.getY() + 1.62), ez = p.getZ() - q.getZ();
                    if (ex * ex + ey * ey + ez * ez > (REACH - 0.4) * (REACH - 0.4)) continue;
                    if (badSpots.contains(q) || !v.canStandAt(q)) continue;
                    // never inside the basin that is being filled
                    if (m != null && t.type == BuildTask.Type.LIQUID && (isWantedLiquid(m, q) || isWantedLiquid(m, q.down()))) continue;
                    // not where a block of the building goes next
                    if (m != null && t.type != BuildTask.Type.DIG && isWantedSolid(m, q)) continue;
                    double d = v.getDistanceSq(q.getX() + 0.5, q.getY(), q.getZ() + 0.5) + Math.abs(q.getY() - v.posY) * 6;
                    if (d < bd) { bd = d; best = q.toImmutable(); }
                }
            }
        }
        return best;
    }

    private static boolean isWantedLiquid(TileBuildMarker m, BlockPos q) {
        IBlockState w = m.wantedAt(q);
        return w != null && BlockItems.isLiquid(w);
    }

    /** Standing (or swimming) where the building wants water: a well shaft, a pool. */
    private boolean inBasin(TileBuildMarker m) {
        BlockPos f = feet();
        return isWantedLiquid(m, f) || isWantedLiquid(m, f.down()) && v.isInWater();
    }

    private boolean isWantedSolid(TileBuildMarker m, BlockPos q) {
        IBlockState w = m.wantedAt(q);
        if (w != null && BlockItems.phase(w) == BlockItems.Phase.SOLID && !BlockItems.matches(world.getBlockState(q), w)) return true;
        IBlockState w2 = m.wantedAt(q.up());
        return w2 != null && BlockItems.phase(w2) == BlockItems.Phase.SOLID && !BlockItems.matches(world.getBlockState(q.up()), w2);
    }

    private void act(TileBuildMarker m, BuildTask t) {
        switch (t.type) {
            case DIG:
            case SCAFFOLD: {
                if (nextToLava(t.pos)) {
                    m.skip(v, t);
                    m.note("lava");
                    task = null;
                    return;
                }
                if (dig(t.pos)) {
                    if (t.type == BuildTask.Type.SCAFFOLD) m.removeScaffold(t.pos);
                    m.done(v, t);
                    task = null;
                }
                return;
            }
            case PATH: {
                ItemStack shovel = takeInHand(SHOVEL);
                if (shovel.isEmpty()) { task = null; return; }
                world.setBlockState(t.pos, Blocks.GRASS_PATH.getDefaultState(), 11);
                world.playSound(null, t.pos, SoundEvents.ITEM_SHOVEL_FLATTEN, SoundCategory.BLOCKS, 1.0F, 1.0F);
                v.getLookHelper().setLookPosition(t.pos.getX() + 0.5, t.pos.getY() + 0.5, t.pos.getZ() + 0.5, 30F, 30F);
                v.swing();
                v.damageTool(1);
                m.done(v, t);
                task = null;
                return;
            }
            case LIQUID:
                pour(m, t);
                return;
            default:
                place(m, t);
        }
    }

    /** Puts the block down like a player: from the bag, not into anybody standing there. */
    private void place(TileBuildMarker m, BuildTask t) {
        v.getLookHelper().setLookPosition(t.pos.getX() + 0.5, t.pos.getY() + 0.5, t.pos.getZ() + 0.5, 30F, 30F);
        IBlockState cur = world.getBlockState(t.pos);
        if (!t.needsItem() && TileBuildMarker.isConvertible(t.state, cur)) {
            // hoe on dirt, shovel on grass
            if (t.state.getBlock() == Blocks.FARMLAND) {
                if (takeInHand(HOE).isEmpty()) { task = null; return; }
                // a crop of the farmer's may stand on it already: only plain dirt and grass get tilled
                if (!BlockItems.isAir(world.getBlockState(t.pos.up()))) { m.skip(v, t); task = null; return; }
                world.setBlockState(t.pos, Blocks.FARMLAND.getDefaultState(), 11);
                world.playSound(null, t.pos, SoundEvents.ITEM_HOE_TILL, SoundCategory.BLOCKS, 1.0F, 1.0F);
                v.damageTool(1);
            } else if (t.state.getBlock() == Blocks.GRASS_PATH) {
                if (takeInHand(SHOVEL).isEmpty()) { task = null; return; }
                world.setBlockState(t.pos, Blocks.GRASS_PATH.getDefaultState(), 11);
                world.playSound(null, t.pos, SoundEvents.ITEM_SHOVEL_FLATTEN, SoundCategory.BLOCKS, 1.0F, 1.0F);
                v.damageTool(1);
            } else {
                world.setBlockState(t.pos, Blocks.DIRT.getDefaultState(), 11);
            }
            v.swing();
            m.done(v, t);
            task = null;
            return;
        }
        AxisAlignedBB box = t.state.getCollisionBoundingBox(world, t.pos);
        if (box != null && box != net.minecraft.block.Block.NULL_AABB) {
            List<EntityLivingBase> in = world.getEntitiesWithinAABB(EntityLivingBase.class, box.offset(t.pos));
            if (!in.isEmpty()) {
                // somebody (maybe itself) stands there: step aside, try again a bit later
                if (in.contains(v)) {
                    spot = null;
                    badSpots.add(feet());
                }
                if (++collisionWait > 200) {
                    m.skip(v, t);
                    task = null;
                }
                return;
            }
        }
        ItemStack want = t.type == BuildTask.Type.FOUNDATION ? ItemStack.EMPTY : t.item;
        int slot = want.isEmpty() ? fillerSlot() : v.inventory.find(s -> BlockItems.fits(s, want));
        if (slot < 0) { task = null; return; }
        ItemStack used = v.inventory.getStackInSlot(slot);
        // farmland, paths and grass start as dirt: tilled or flattened on the next round
        IBlockState state = BlockItems.placedState(t.state);
        if (t.type == BuildTask.Type.FOUNDATION) {
            state = ((net.minecraft.item.ItemBlock) used.getItem()).getBlock().getStateFromMeta(used.getMetadata());
        }
        if (state != t.state) m.rescanSoon();
        BlockPos cp = BlockItems.companionPos(t.pos, state);
        IBlockState companion = cp == null ? null : m.wantedAt(cp);
        int bedColor = used.getItem() == Items.BED ? used.getMetadata() : 14;
        BlockItems.place(world, t.pos, state, companion, bedColor);
        SoundType sound = state.getBlock().getSoundType(state, world, t.pos, v);
        world.playSound(null, t.pos, sound.getPlaceSound(), SoundCategory.BLOCKS, (sound.getVolume() + 1.0F) / 2.0F, sound.getPitch() * 0.8F);
        v.inventory.decrStackSize(slot, Math.max(1, t.type == BuildTask.Type.FOUNDATION ? 1 : t.item.getCount()));
        v.swing();
        m.done(v, t);
        task = null;
    }

    /**
     * Foundation and scaffold blocks: dirt and stone first, cobblestone only beyond what the blueprint itself
     * needs (the foundation used to eat the cobble of the walls, then the house stood half-built).
     */
    private int fillerSlot() {
        Item cobble = Item.getItemFromBlock(Blocks.COBBLESTONE);
        int slot = v.inventory.find(s -> s.getItem() == Item.getItemFromBlock(Blocks.DIRT));
        if (slot < 0) slot = v.inventory.find(s -> isFillerStack(s) && s.getItem() != cobble);
        TileBuildMarker m = marker();
        if (slot < 0 && (m == null || spareFiller(m) > 0)) slot = v.inventory.find(s -> s.getItem() == cobble);
        return slot;
    }

    /** Filler worth fetching: anything but cobblestone while the blueprint still needs cobble. */
    private Predicate<ItemStack> fetchFiller(TileBuildMarker m) {
        boolean cobbleNeeded = false;
        for (ItemStack n : m.needs()) if (n.getItem() == Item.getItemFromBlock(Blocks.COBBLESTONE)) cobbleNeeded = true;
        if (!cobbleNeeded) return BuilderJob::isFillerStack;
        return s -> isFillerStack(s) && s.getItem() != Item.getItemFromBlock(Blocks.COBBLESTONE);
    }

    /** Water from a bucket (refilled at the nearest spring when it only has an empty one). */
    private void pour(TileBuildMarker m, BuildTask t) {
        int slot = v.inventory.find(s -> BlockItems.fits(s, t.item));
        if (slot < 0 && WATER.test(t.item) && v.inventory.find(BUCKET) >= 0) {
            fillBucket(m);
            return;
        }
        if (slot < 0) { task = null; return; }
        BlockPos aim = pourAim(m, t);
        v.getLookHelper().setLookPosition(aim.getX() + 0.5, aim.getY() + 0.5, aim.getZ() + 0.5, 30F, 30F);
        world.setBlockState(t.pos, t.state.getBlock() instanceof BlockLiquid
                ? t.state.getBlock().getDefaultState() : t.state, 11);
        world.playSound(null, aim, t.state.getMaterial() == net.minecraft.block.material.Material.LAVA
                ? SoundEvents.ITEM_BUCKET_EMPTY_LAVA : SoundEvents.ITEM_BUCKET_EMPTY, SoundCategory.BLOCKS, 1.0F, 1.0F);
        v.inventory.decrStackSize(slot, 1);
        v.inventory.addOrDrop(new ItemStack(Items.BUCKET));
        v.swing();
        m.done(v, t);
        m.rescanSoon();
        task = null;
    }

    /**
     * Walks to the nearest water that does not run dry (a lake, a river, a 2x2 pool, a finished field channel) and
     * fills every empty bucket it carries there. Single water blocks are never taken: that would be somebody's
     * farm water or the last bit of a pond.
     */
    private void fillBucket(TileBuildMarker m) {
        if (waterSource == null || !BlockItems.isInfiniteWater(world, waterSource)) waterSource = findSpring(m);
        if (waterSource == null) {
            m.note("no_water");
            if (task != null) m.skip(v, task);
            task = null;
            return;
        }
        status = "build: water from " + waterSource + " " + moveDebug();
        if (!inReach(waterSource)) {
            if (!getDown()) return;
            if (++springTicks > 1200) {
                markUnreachable(waterSource, 6000);
                waterSource = null;
                springTicks = 0;
                clearMove();
                return;
            }
            BlockPos s = v.standSpot(waterSource);
            if (goTo(s, 1.0) || stuckFor(200)) {
                if (!inReach(waterSource)) { markUnreachable(waterSource, 2400); waterSource = null; clearMove(); }
            }
            return;
        }
        springTicks = 0;
        v.getLookHelper().setLookPosition(waterSource.getX() + 0.5, waterSource.getY() + 0.5, waterSource.getZ() + 0.5, 30F, 30F);
        int filled = 0;
        for (int slot = v.inventory.find(BUCKET); slot >= 0 && filled < 4; slot = v.inventory.find(BUCKET)) {
            // the spring fills up again at once: one dip per bucket
            v.inventory.decrStackSize(slot, 1);
            v.inventory.addOrDrop(new ItemStack(Items.WATER_BUCKET));
            filled++;
        }
        if (filled > 0) {
            world.playSound(null, waterSource, SoundEvents.ITEM_BUCKET_FILL, SoundCategory.BLOCKS, 1.0F, 1.0F);
            v.swing();
            HelpfulVillagers.LOG.debug("[build] {} filled {} bucket(s) at {}", v.getEntityId(), filled, waterSource);
        }
    }

    private int springTicks;

    /** Nearest never-ending water around the builder, then around the site. */
    private BlockPos findSpring(TileBuildMarker m) {
        BlockPos best = springNear(v.getPosition(), 24, -8, 6);
        return best != null ? best : springNear(m.getPos(), 48, -10, 8);
    }

    private BlockPos springNear(BlockPos c, int r, int down, int up) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        BlockPos me = v.getPosition();
        for (BlockPos p : BlockPos.getAllInBoxMutable(c.add(-r, down, -r), c.add(r, up, r))) {
            if (!world.isBlockLoaded(p) || world.getBlockState(p).getMaterial() != net.minecraft.block.material.Material.WATER) continue;
            // something to stand on next to it or right above
            if (!BlockItems.isInfiniteWater(world, p) || isUnreachable(p) || !world.isAirBlock(p.up())) continue;
            double d = p.distanceSq(me);
            if (d < bd) { bd = d; best = p.toImmutable(); }
        }
        return best;
    }

    private boolean nextToLava(BlockPos p) {
        for (EnumFacing f : EnumFacing.values()) {
            if (world.getBlockState(p.offset(f)).getMaterial() == net.minecraft.block.material.Material.LAVA) return true;
        }
        return false;
    }

    /** Puts a tool of that kind in the hand (the old one goes into the bag); EMPTY when there is none. */
    private ItemStack takeInHand(Predicate<ItemStack> kind) {
        if (kind.test(v.getHeldItemMainhand())) return v.getHeldItemMainhand();
        int slot = v.inventory.find(kind);
        if (slot < 0) return ItemStack.EMPTY;
        v.inventory.equipTool(slot);
        return v.getHeldItemMainhand();
    }

    // --- digging its own dirt ---------------------------------------------------------------------------

    private BlockPos dirtTarget;
    private int dirtTicks;
    private final Set<BlockPos> dirtDug = new HashSet<>();

    /**
     * Foundation holes want filler and the bag and the chests have none: dig grass/dirt off the surface around
     * the site like a player would, a block here and there (never two side by side, never inside the site, next
     * to paths, farmland or water). True while busy with it. Before, the builders waited until the player
     * filled the hole himself.
     */
    private boolean gatherFiller(TileBuildMarker m) {
        if (dirtTarget == null) {
            boolean foundationOpen = false;
            for (BuildTask t : m.openTasks()) if (t.type == BuildTask.Type.FOUNDATION) { foundationOpen = true; break; }
            if (!foundationOpen || v.inventory.find(BuilderJob::isFillerStack) >= 0) return false;
        }
        if (v.inventory.isMainFull() || v.inventory.count(BuilderJob::isFillerStack) >= 32) { dirtTarget = null; return false; }
        if (!getDown()) return true;
        if (dirtTarget == null || ++dirtTicks > 600 || !isDiggableSoil(m, dirtTarget)) {
            if (dirtTarget != null && dirtTicks > 600) dirtDug.add(dirtTarget);
            dirtTarget = findSoil(m);
            dirtTicks = 0;
            if (dirtTarget == null) { m.note("no_scaffold"); return false; }
        }
        status = "build: digging dirt at " + dirtTarget + " " + moveDebug();
        if (inReach(dirtTarget)) {
            clearMove();
            takeInHand(SHOVEL);
            if (dig(dirtTarget)) {
                dirtDug.add(dirtTarget);
                dirtTarget = null;
                progressed();
            }
            return true;
        }
        BlockPos stand = v.standSpot(dirtTarget);
        if (stand == null || isUnreachable(stand) || goTo(stand, 1.0) && !inReach(dirtTarget) || stuckFor(200)) {
            dirtDug.add(dirtTarget);
            dirtTarget = null;
            clearMove();
        }
        return true;
    }

    private boolean isDiggableSoil(TileBuildMarker m, BlockPos p) {
        IBlockState s = world.getBlockState(p);
        if (s.getBlock() != Blocks.GRASS && s.getBlock() != Blocks.DIRT) return false;
        if (!world.isAirBlock(p.up()) || !world.canSeeSky(p.up())) return false;
        if (m.siteBounds().grow(2).contains(new net.minecraft.util.math.Vec3d(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5))) return false;
        for (EnumFacing d : EnumFacing.Plane.HORIZONTAL) {
            BlockPos n = p.offset(d);
            if (dirtDug.contains(n)) return false;
            IBlockState ns = world.getBlockState(n);
            // a hole next to water floods, next to a path or a field it spoils it
            if (ns.getMaterial().isLiquid() || ns.getBlock() == Blocks.GRASS_PATH || ns.getBlock() == Blocks.FARMLAND) return false;
            if (!ns.getMaterial().blocksMovement()) return false;
        }
        return !world.getBlockState(p.down()).getMaterial().isLiquid() && !isUnreachable(p);
    }

    private BlockPos findSoil(TileBuildMarker m) {
        BlockPos c = m.getPos();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int dx = -24; dx <= 24; dx++) {
            for (int dz = -24; dz <= 24; dz++) {
                if ((dx + dz & 1) != 0) continue;
                BlockPos col = c.add(dx, 0, dz);
                if (!world.isBlockLoaded(col)) continue;
                BlockPos top = world.getHeight(col).down();
                if (Math.abs(top.getY() - c.getY()) > 6 || !isDiggableSoil(m, top)) continue;
                double d = v.getDistanceSq(top);
                if (d < bd) { bd = d; best = top; }
            }
        }
        return best;
    }

    // --- scaffolding ----------------------------------------------------------------------------------

    /**
     * A column next to the block where a pillar can go up: free all the way, not where the building has a wall,
     * not more than 12 high.
     */
    private boolean choosePillar(TileBuildMarker m, BuildTask t) {
        if (v.inventory.find(BuilderJob::isFillerStack) < 0) {
            m.note("no_scaffold");
            return false;
        }
        int topFeet = t.pos.getY() - 1;
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int r = 1; r <= 3; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = t.pos.getX() + dx, z = t.pos.getZ() + dz;
                    // ground under the column
                    int gy = Integer.MIN_VALUE;
                    for (int y = topFeet; y > topFeet - 14; y--) {
                        BlockPos b = new BlockPos(x, y - 1, z);
                        if (world.getBlockState(b).getMaterial().blocksMovement()) { gy = y; break; }
                    }
                    if (gy == Integer.MIN_VALUE || topFeet - gy > 12 || gy > topFeet) continue;
                    boolean free = true;
                    for (int y = gy; y <= topFeet + 1 && free; y++) {
                        BlockPos c = new BlockPos(x, y, z);
                        IBlockState s = world.getBlockState(c);
                        if (c.equals(t.pos) || s.getMaterial().blocksMovement() || s.getMaterial().isLiquid()) free = false;
                        IBlockState w = m.wantedAt(c);
                        if (w != null && !BlockItems.isAir(w)) free = false;
                    }
                    if (!free) continue;
                    BlockPos base = new BlockPos(x, gy, z);
                    if (badSpots.contains(base)) continue;
                    double d = v.getDistanceSq(base) + (topFeet - gy) * 4 + r * 8;
                    if (d < bd) { bd = d; best = base; }
                }
            }
        }
        if (best == null) return false;
        pillarBase = best;
        pillarFeetY = topFeet;
        pillarTicks = 0;
        return true;
    }

    /** One tick of building the pillar: walk onto the base, jump, put a block under the feet. True while busy. */
    private boolean pillarUp(TileBuildMarker m, BuildTask t) {
        if (++pillarTicks > 1200) {
            badSpots.add(pillarBase);
            pillarBase = null;
            return false;
        }
        double cx = pillarBase.getX() + 0.5, cz = pillarBase.getZ() + 0.5;
        boolean onColumn = Math.abs(v.posX - cx) < 0.35 && Math.abs(v.posZ - cz) < 0.35;
        if (!onColumn) {
            if (v.posY >= pillarBase.getY() - 0.5 && v.getDistanceSq(cx, v.posY, cz) < 2.5) {
                v.getNavigator().clearPath();
                v.getMoveHelper().setMoveTo(cx, v.posY, cz, 0.4);
            } else if (stuckFor(200)) {
                badSpots.add(pillarBase);
                pillarBase = null;
                return false;
            } else {
                goTo(pillarBase, 0.4);
            }
            return true;
        }
        v.getNavigator().clearPath();
        v.getMoveHelper().setMoveTo(cx, v.posY, cz, 0.3);
        if (inReach(t.pos) && v.onGround) {
            pillarBase = null;
            return false;
        }
        int feetY = (int) Math.floor(v.posY + 0.05);
        if (feetY >= pillarFeetY && v.onGround) {
            pillarBase = null;
            return false;
        }
        if (v.onGround) {
            // jumping on the spot without the pillar growing (head against something, a block it cannot put
            // there): give this column up instead of hopping for a minute
            if (feetY != pillarJumpY) { pillarJumpY = feetY; pillarJumps = 0; }
            if (++pillarJumps > 6) {
                HelpfulVillagers.LOG.debug("[build] {} pillar at {} does not grow, giving it up", v.getEntityId(), pillarBase);
                badSpots.add(pillarBase);
                pillarBase = null;
                pillarJumps = 0;
                return false;
            }
            v.getJumpHelper().setJumping();
            pillarCell = new BlockPos(pillarBase.getX(), feetY, pillarBase.getZ());
        } else if (pillarCell != null && v.posY >= pillarCell.getY() + 1.0 && world.isAirBlock(pillarCell)) {
            int slot = fillerSlot();
            if (slot < 0) { pillarBase = null; return false; }
            ItemStack fill = v.inventory.getStackInSlot(slot);
            IBlockState state = ((net.minecraft.item.ItemBlock) fill.getItem()).getBlock().getStateFromMeta(fill.getMetadata());
            world.setBlockState(pillarCell, state);
            world.playSound(null, pillarCell, state.getBlock().getSoundType(state, world, pillarCell, v).getPlaceSound(), SoundCategory.BLOCKS, 1.0F, 0.8F);
            v.inventory.decrStackSize(slot, 1);
            m.addScaffold(pillarCell);
            v.swing();
            pillarCell = null;
        }
        return true;
    }

    /** Digs the scaffold block under its feet (and drops down one). */
    private void descendStep(TileBuildMarker m) {
        BlockPos under = new BlockPos(v.posX, v.posY - 0.5, v.posZ);
        if (!isPillar(m, under)) return;
        v.getNavigator().clearPath();
        if (dig(under)) m.removeScaffold(under);
    }

    private boolean onScaffold(TileBuildMarker m) {
        return m != null && isPillar(m, new BlockPos(v.posX, v.posY - 0.5, v.posZ));
    }

    /**
     * A block of a scaffold pillar (dirt/cobblestone it stands on). Ladder rungs are scaffolding too, but they
     * are climbed, not dug away under the feet: they are taken back by {@link #climbOut} and at the end.
     */
    private boolean isPillar(TileBuildMarker m, BlockPos p) {
        return m.isScaffold(p) && world.getBlockState(p).getBlock() != Blocks.LADDER;
    }

    private boolean inPit(TileBuildMarker m, Blueprint.Placement pl) {
        if (!pl.bounds().grow(1, 0, 1).contains(new net.minecraft.util.math.Vec3d(v.posX, Math.max(v.posY, pl.min.getY() + 0.5), v.posZ))) return false;
        return v.posY < pl.groundY() - 1.5;
    }

    /**
     * Climbs out of a pit on ladders it hangs on the wall as it goes; the rungs two below its feet come back
     * into the bag, so only the top ones are left (dug at the end like the rest of the scaffolding).
     */
    private void climbOut(TileBuildMarker m, int exitY) {
        BlockPos f = feet();
        boolean swimming = v.isInWater() && inBasin(m);
        if (++climbTicks > 900 || swimming && climbTicks > 80) {
            BlockPos rim = rimSpot(f, exitY);
            if (rim != null && v.unobserved()) {
                HelpfulVillagers.LOG.debug("[build] {} out of the pit by teleport to {}", v.getEntityId(), rim);
                v.setPositionAndUpdate(rim.getX() + 0.5, rim.getY(), rim.getZ() + 0.5);
            }
            climbTicks = 0;
            return;
        }
        if (swimming) {
            v.getNavigator().clearPath();
            // up and toward the rim; the water lifts it over a one-block edge
            BlockPos rim = rimSpot(f, Math.max(exitY, f.getY()));
            if (rim != null) v.getMoveHelper().setMoveTo(rim.getX() + 0.5, rim.getY(), rim.getZ() + 0.5, 0.6);
            v.getJumpHelper().setJumping();
            status = "build: swimming out of the basin";
            return;
        }
        if (f.getY() >= exitY) {
            v.getNavigator().clearPath();
            BlockPos rim = rimSpot(f, exitY);
            if (rim != null) {
                v.getMoveHelper().setMoveTo(rim.getX() + 0.5, rim.getY(), rim.getZ() + 0.5, 0.5);
                if (v.collidedHorizontally && v.onGround) v.getJumpHelper().setJumping();
            }
            return;
        }
        // like a player: walk out over steps the planner finds (it digs steps into the ground and puts scaffold
        // blocks where the house stays air). No more ladders: villagers hung on them and got stuck
        if (climbRim == null || climbTicks % 200 == 1) climbRim = rimSpot(new BlockPos(f.getX(), exitY, f.getZ()), exitY);
        if (climbRim != null && climbTicks < 500 && !isUnreachable(climbRim)) {
            status = "build: walking out of the pit " + moveDebug();
            if (goTo(climbRim, 0.9)) climbRim = null;
            return;
        }
        // no way out on foot: a dirt pillar right here
        v.getNavigator().clearPath();
        status = "build: pillar out of the pit " + f.getY() + "->" + exitY;
        if (v.onGround) {
            if (world.isAirBlock(f.up(2))) v.getJumpHelper().setJumping();
            else if (mayBreakInWay(f.up(2))) dig(f.up(2));
        } else if (v.posY >= f.getY() + 1.0 && world.isAirBlock(f) && fillerSlot() >= 0) {
            int slot = fillerSlot();
            ItemStack fill = v.inventory.getStackInSlot(slot);
            world.setBlockState(f, ((net.minecraft.item.ItemBlock) fill.getItem()).getBlock().getStateFromMeta(fill.getMetadata()));
            v.inventory.decrStackSize(slot, 1);
            m.addScaffold(f);
        }
    }

    private BlockPos climbRim;

    /** A cell next to the pit top to step onto. */
    private BlockPos rimSpot(BlockPos f, int exitY) {
        for (int r = 1; r <= 3; r++) {
            for (EnumFacing d : EnumFacing.Plane.HORIZONTAL) {
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos c = new BlockPos(f.getX(), Math.max(exitY, f.getY()) + dy, f.getZ()).offset(d, r);
                    if (v.canStandAt(c)) return c;
                }
            }
        }
        BlockPos up = world.getHeight(f);
        return v.canStandAt(up) ? up : null;
    }

    /** Off the scaffold and out of the pit before walking anywhere. True when on solid ground. */
    private boolean getDown() {
        TileBuildMarker m = marker();
        if (m == null) return true;
        if (onScaffold(m)) {
            status = "getting down the scaffold";
            descendStep(m);
            return false;
        }
        Blueprint.Placement pl = m.isPathMode() ? null : m.placement();
        if (pl != null && (inPit(m, pl) || v.isInWater() && inBasin(m))) {
            climbOut(m, pl.groundY());
            return false;
        }
        climbTicks = 0;
        return true;
    }

    // --- supplies -------------------------------------------------------------------------------------

    /** Materials, tools, ladders, buckets: fetched from the chests or ordered. True while on a supply trip. */
    private boolean supplies(TileBuildMarker m) {
        if (fetchList != null) {
            if (!getDown()) { status = "supplies: getting down"; return true; }
            runFetch();
            return true;
        }
        if (--supplyCheck > 0) return false;
        supplyCheck = 300;
        VillageRecord village = v.village();
        GuildHall hall = v.hall();
        if (village == null || hall == null) return false;
        List<ItemStack> lack = new ArrayList<>();
        List<Predicate<ItemStack>> kinds = new ArrayList<>();
        int freeSlots = 0;
        for (int i = 0; i < VillagerInventory.MAIN; i++) if (v.inventory.getStackInSlot(i).isEmpty()) freeSlots++;
        boolean liquids = false, farmland = false, high = false, deep = false, stone = false;
        for (ItemStack n : m.needs()) if (WATER.test(n)) liquids = true;
        for (BuildTask t : m.openTasks()) {
            if (t.type == BuildTask.Type.LIQUID) liquids = true;
            if (t.type == BuildTask.Type.PLACE && !t.needsItem() && t.state.getBlock() == Blocks.FARMLAND) farmland = true;
            if (t.type == BuildTask.Type.DIG && world.getBlockState(t.pos).getMaterial() == net.minecraft.block.material.Material.ROCK) stone = true;
        }
        Blueprint.Placement pl = m.isPathMode() ? null : m.placement();
        if (pl != null) {
            high = pl.size.getY() - pl.blueprint.ground > 4;
            deep = pl.blueprint.ground > 2;
        }
        if (farmland && !has(HOE)) { lack.add(new ItemStack(Items.WOODEN_HOE)); kinds.add(HOE); }
        if (stone && !has(PICKAXE)) { lack.add(new ItemStack(Items.WOODEN_PICKAXE)); kinds.add(PICKAXE); }
        if (liquids && !has(WATER) && !has(BUCKET)) { lack.add(new ItemStack(Items.BUCKET)); kinds.add(s -> WATER.test(s) || BUCKET.test(s)); }
        // filler: foundation blocks (any of cobble/dirt/stone) plus some for scaffolding
        int spare = spareFiller(m);
        int fillWant = Math.min(m.fillerNeed(), 128) + (high || deep ? 12 : 0);
        if (spare < fillWant) {
            int n = Math.min(fillWant - spare + (high || deep ? 12 : 0), 128);
            lack.add(new ItemStack(Blocks.DIRT, n));
            kinds.add(fetchFiller(m));
        }
        // building materials, the current phase first, as much as the bag takes
        List<ItemStack> ordered = new ArrayList<>();
        List<ItemStack> later = new ArrayList<>();
        List<BuildTask> open = m.openTasks();
        for (ItemStack n : m.needs()) {
            boolean now = false;
            for (BuildTask t : open) if (t.needsItem() && BlockItems.fits(n, t.item)) { now = true; break; }
            (now ? ordered : later).add(n);
        }
        ordered.addAll(later);
        int stacks = 0;
        boolean bagTooFull = false;
        for (ItemStack n : ordered) {
            if (WATER.test(n)) continue;
            int have = bagCount(n);
            if (have >= n.getCount()) continue;
            if (stacks >= Math.max(0, freeSlots - 2)) { bagTooFull = true; break; }
            ItemStack l = n.copy();
            l.setCount(Math.min(n.getCount() - have, l.getMaxStackSize() * 4));
            stacks += (l.getCount() + l.getMaxStackSize() - 1) / l.getMaxStackSize();
            lack.add(l);
            kinds.add(s -> BlockItems.fits(s, n));
        }
        // own orders for things that turned up meanwhile (the player brought them) are dropped before anybody starts
        village.queue.removeIf(o -> !o.byPlayer() && v.getUniqueID().equals(o.assignee) && o.forProfession == Profession.BUILDER
                && lack.stream().noneMatch(l -> BlockItems.fits(o.item, l) || l.getItem() == Item.getItemFromBlock(Blocks.COBBLESTONE) && isFillerStack(o.item)));
        // the bag is full of dug-out dirt, flowers, sand: empty it first, then come back for the materials
        if (bagTooFull && hasSomethingToStore()) {
            HelpfulVillagers.LOG.debug("[build] {} bag too full for materials: storing first", v.getEntityId());
            storeRequested = true;
            supplyCheck = 40;
            return false;
        }
        if (lack.isEmpty()) {
            m.reportMissing(new ArrayList<>());
            return false;
        }
        Predicate<ItemStack> any = s -> {
            for (Predicate<ItemStack> k : kinds) if (k.test(s)) return true;
            return false;
        };
        fetchTried.clear();
        // no free slot and nothing to store: fetching would bring nothing back (it walked to the chest and
        // back every few seconds) - build with what is in the bag
        if (freeSlots == 0) {
            supplyCheck = 200;
            return false;
        }
        BlockPos chest = reachableChestWith(village, hall, any);
        if (chest == null) HelpfulVillagers.LOG.debug("[build] {} no chest for {} (storages {})", v.getEntityId(), lack, village.storagePositions(hall).size());
        if (chest != null) {
            fetchList = lack;
            fetchKinds = kinds;
            fetchChest = chest;
            fetchTicks = 1600;
            HelpfulVillagers.LOG.debug("[build] {} fetches {} from {}", v.getEntityId(), lack, chest);
            return true;
        }
        orderMissing(m, village, lack);
        return false;
    }

    private List<Predicate<ItemStack>> fetchKinds;

    /**
     * Nearest village storage holding something of {@code any} that is not known to be out of reach (one chest
     * the builder failed to get to no longer hides all the others).
     */
    private BlockPos reachableChestWith(VillageRecord village, GuildHall hall, Predicate<ItemStack> any) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        BlockPos at = v.getPosition();
        for (BlockPos p : village.storagePositions(hall)) {
            if (fetchTried.contains(p) || isUnreachable(p)) continue;
            double d = p.distanceSq(at);
            if (d >= bd) continue;
            IItemHandler h = StorageAccess.handler(world, p);
            if (h == null || !StorageAccess.contains(h, any)) continue;
            best = p;
            bd = d;
        }
        return best;
    }

    private BlockPos nextFetchChest(VillageRecord village, GuildHall hall) {
        if (fetchList == null) return null;
        // drop what is complete, list and filters side by side (they are matched by index)
        for (int i = fetchList.size() - 1; i >= 0; i--) {
            if (!fetchList.get(i).isEmpty()) continue;
            fetchList.remove(i);
            if (i < fetchKinds.size()) fetchKinds.remove(i);
        }
        if (fetchList.isEmpty() || v.inventory.isMainFull()) return null;
        List<Predicate<ItemStack>> kinds = new ArrayList<>(fetchKinds);
        return reachableChestWith(village, hall, s -> {
            for (Predicate<ItemStack> kk : kinds) if (kk.test(s)) return true;
            return false;
        });
    }

    private void runFetch() {
        VillageRecord village = v.village();
        GuildHall hall = v.hall();
        if (village == null || hall == null || --fetchTicks <= 0 || fetchChest == null) {
            endFetch();
            return;
        }
        status = "supplies: to " + fetchChest + " " + moveDebug();
        if (!goTo(fetchChest, 2.5)) {
            if (stuckFor(200)) {
                // another chest may have it too: try that one before giving up and ordering
                markUnreachable(fetchChest, 1200);
                fetchTried.add(fetchChest);
                clearMove();
                fetchChest = nextFetchChest(village, hall);
                if (fetchChest == null) endFetch();
            }
            return;
        }
        // this chest and the ones right next to it (double chests, chest walls) in one visit
        List<BlockPos> here = village.chestsNear(fetchChest, 3.0);
        if (!here.contains(fetchChest)) here.add(0, fetchChest);
        for (BlockPos cp : here) {
            IItemHandler h = StorageAccess.handler(world, cp);
            fetchTried.add(cp);
            if (h != null && takeFetchFrom(h)) {
                StorageAnimator.open(world, cp, 20);
                v.swing();
            }
        }
        // more of it in another chest?
        fetchChest = nextFetchChest(village, hall);
        if (fetchChest == null) endFetch();
    }

    /** Takes what the fetch list wants out of one storage; true if anything came out. */
    private boolean takeFetchFrom(IItemHandler h) {
        boolean got = false;
        for (int i = 0; i < fetchList.size() && i < fetchKinds.size(); i++) {
            ItemStack l = fetchList.get(i);
            Predicate<ItemStack> k = fetchKinds.get(i);
            for (int guard = 0; guard < 8 && l.getCount() > 0 && !v.inventory.isMainFull(); guard++) {
                ItemStack part = StorageAccess.extract(h, k, Math.min(l.getCount(), 64));
                if (part.isEmpty()) break;
                l.shrink(part.getCount());
                v.inventory.addOrDrop(part);
                got = true;
            }
        }
        return got;
    }

    private void endFetch() {
        TileBuildMarker m = marker();
        VillageRecord village = v.village();
        List<ItemStack> left = fetchList;
        fetchList = null;
        fetchKinds = null;
        fetchChest = null;
        v.equipToolFromInventory();
        if (m != null && village != null && left != null && !left.isEmpty()) orderMissing(m, village, left);
        supplyCheck = 60;
    }

    /**
     * What the chests do not have: crafted by the builder itself when it knows the recipe and the village has
     * the materials, ordered from the village crafters otherwise; raw materials end up in the marker's
     * "missing" list for the player.
     */
    private void orderMissing(TileBuildMarker m, VillageRecord village, List<ItemStack> lack) {
        List<ItemStack> missing = new ArrayList<>();
        List<ItemStack> stock = village.stockSnapshot(world);
        int placed = 0;
        for (ItemStack l : lack) {
            if (l.isEmpty()) continue;
            ItemStack want = l.copy();
            int n = Math.min(want.getCount(), want.getMaxStackSize());
            if (n <= 0) continue;
            want.setCount(n);
            // dirt for scaffolding is dug, not crafted
            if (want.getItem() == Item.getItemFromBlock(Blocks.DIRT) && want.getCount() <= 24) {
                missing.add(want);
                continue;
            }
            if (hasOrder(village, want)) continue;
            if (placed >= 8) continue;
            CraftPlan plan = CraftPlanner.plan(want, n, stock);
            if (!plan.ok()) {
                if (plan.missing.isEmpty()) missing.add(want);
                else for (ItemStack x : plan.missing) addMerged(missing, x);
                continue;
            }
            CraftOrder o = new CraftOrder(want, v.getDisplayName().getUnformattedText(), null, Profession.BUILDER);
            // the village crafter makes it when there is one (the builder keeps building meanwhile)
            java.util.UUID crafter = village.crafterFor(world, want, v);
            if (crafter != null) o.assignTo(crafter);
            else if (v.canCraft(want)) o.assignTo(v.getUniqueID());
            village.addOrder(o);
            placed++;
            HelpfulVillagers.LOG.debug("[build] {} orders {} (self={})", v.getEntityId(), want, o.assignee != null);
        }
        m.reportMissing(missing);
        if (!missing.isEmpty()) m.note("missing");
    }

    private static void addMerged(List<ItemStack> list, ItemStack s) {
        for (ItemStack e : list) {
            if (InventoryUtil.same(e, s)) {
                e.grow(s.getCount());
                return;
            }
        }
        list.add(s.copy());
    }

    private boolean hasOrder(VillageRecord village, ItemStack item) {
        for (CraftOrder o : village.queue) {
            if (!o.byPlayer() && o.forProfession == Profession.BUILDER && InventoryUtil.same(o.item, item)) return true;
        }
        for (CraftOrder o : village.active) {
            if (!o.byPlayer() && o.forProfession == Profession.BUILDER && InventoryUtil.same(o.item, item)) return true;
        }
        return false;
    }

    // --- saving ---------------------------------------------------------------------------------------

    @Override
    public NBTTagCompound write() {
        NBTTagCompound t = super.write();
        if (markerPos != null) t.setLong("BuildSite", markerPos.toLong());
        return t;
    }

    @Override
    public void read(NBTTagCompound tag) {
        super.read(tag);
        markerPos = tag.hasKey("BuildSite") ? BlockPos.fromLong(tag.getLong("BuildSite")) : null;
    }

    /** One line for /hvdebug. */
    public String debugLine() {
        return "site=" + markerPos + " task=" + task + " spot=" + spot + " pillar=" + pillarBase + " fetch=" + fetchList;
    }
}
