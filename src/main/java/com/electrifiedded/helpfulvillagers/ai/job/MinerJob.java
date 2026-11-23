package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.helpfulvillagers.ModConfig;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Digs a 2x2 spiral staircase down to the configured depth outside the village, mines every ore vein
 * it uncovers, then runs a strip tunnel from the bottom. Like the original, the miner climbs the shaft
 * "off screen": it is moved to the top when it heads home and back to its stair when it returns.
 * <p>
 * When a quarry marker torch is in reach of the village, the miner works that quarry instead
 * ({@link QuarryWork}); the own shaft is the fallback when there is none.
 */
public class MinerJob extends WorkerJob {

    private static final EnumFacing[] SPIRAL = {EnumFacing.SOUTH, EnumFacing.WEST, EnumFacing.NORTH, EnumFacing.EAST};
    private static final int TUNNEL_LENGTH = 40;

    private BlockPos top;
    private int startDir;
    /** number of stairs already finished */
    private int depth;
    /** blocks of strip tunnel already dug */
    private int tunnel = -1;
    private BlockPos explore;
    private int searchDistance = 10;
    private final List<BlockPos> vein = new ArrayList<>();

    private final QuarryWork quarry;

    MinerJob(EntityHelpfulVillager v) {
        super(v);
        quarry = new QuarryWork(this, v);
    }

    /** Working a marked quarry and standing in its pit. */
    @Override
    protected boolean inWorkArea(BlockPos p) {
        if (quarry.areaContains(p)) return true;
        // around and under its own shaft everything is the miner's to dig
        return top != null && p.getY() < top.getY() && Math.abs(p.getX() - top.getX()) <= 8 && Math.abs(p.getZ() - top.getZ()) <= 8;
    }

    /**
     * In a quarry pit: stairs are never dug through, the layers still to come neither (no holes to fall in);
     * only blocks of the working layer and above, which are dug anyway.
     */
    @Override
    protected boolean mayBreakInWay(BlockPos p) {
        Boolean q = quarry.mayBreak(p);
        if (q == null) return super.mayBreakInWay(p);
        IBlockState s = world.getBlockState(p);
        return q && s.getBlockHardness(world, p) >= 0 && world.getTileEntity(p) == null;
    }

    /** In a quarry pit: missing stairs may be put back, pillars and bridges only below the working layer. */
    @Override
    protected boolean mayPlaceInWay(BlockPos p) {
        Boolean q = quarry.mayPlace(p);
        return q == null || q;
    }

    /** Rain does not reach a shaft or a pit: miners keep the working hours of the clock, not of the sky. */
    @Override
    protected boolean worksNow() {
        if (super.worksNow()) return true;
        long t = world.getWorldTime() % 24000L;
        return t < 12000L || t > 23500L;
    }

    public boolean inQuarry() {
        return quarry.inPit();
    }

    @Override
    public boolean softLanding() {
        // in the pit, in its shaft or anywhere under the surface: miners know how to climb down
        return inQuarry() || underground || !world.canSeeSky(v.getPosition());
    }

    @Override
    public boolean onHazard(net.minecraft.util.DamageSource source, float amount) {
        if (quarry.assigned()) quarry.emergency();
        else climbOut();
        // burns that would leave it nearly dead are shrugged off: it got out in time
        return v.getHealth() - amount < 6.0F;
    }

    @Override
    protected boolean acceptDrop(ItemStack drop) {
        if (!quarry.discardsJunk() || !isJunk(drop)) return true;
        // keep a stack of filler for sealing lava and patching stairs, throw the rest away
        return v.inventory.count(s -> s.getItem() == drop.getItem()) < keep(drop);
    }

    @Override
    protected boolean discardJunkWhenFull() {
        // every chest is full: junk goes, the valuable stuff stays in the bag
        boolean removed = false;
        java.util.Map<Item, Integer> kept = new java.util.HashMap<>();
        for (int i = 0; i < com.electrifiedded.helpfulvillagers.entity.VillagerInventory.MAIN; i++) {
            ItemStack s = v.inventory.getStackInSlot(i);
            if (s.isEmpty() || !isJunk(s)) continue;
            int have = kept.getOrDefault(s.getItem(), 0);
            int keepHere = Math.max(0, Math.min(s.getCount(), keep(s) - have));
            kept.put(s.getItem(), have + keepHere);
            if (keepHere < s.getCount()) {
                removed = true;
                if (keepHere == 0) v.inventory.setInventorySlotContents(i, ItemStack.EMPTY);
                else s.setCount(keepHere);
            }
        }
        if (removed) v.inventory.markDirty();
        return removed;
    }

    static boolean isJunk(ItemStack s) {
        Item i = s.getItem();
        return i == Item.getItemFromBlock(Blocks.COBBLESTONE) || i == Item.getItemFromBlock(Blocks.DIRT)
                || i == Item.getItemFromBlock(Blocks.GRAVEL) || i == Item.getItemFromBlock(Blocks.STONE)
                || i == Item.getItemFromBlock(Blocks.NETHERRACK) || i == Item.getItemFromBlock(Blocks.SAND)
                || i == Item.getItemFromBlock(Blocks.SANDSTONE);
    }

    @Override
    protected int keep(ItemStack stack) {
        // a few blocks to patch stair holes with; everything else (stone, extra dirt) goes to the chest
        Item i = stack.getItem();
        if (i == Item.getItemFromBlock(Blocks.COBBLESTONE)) return 32;
        if (i == Item.getItemFromBlock(Blocks.DIRT)) return 16;
        if (i == net.minecraft.init.Items.WATER_BUCKET || i == net.minecraft.init.Items.BUCKET) return 1;
        // the pickaxe waits in the bag while the shovel is in hand (and the other way round)
        if (profession().isTool(stack) || profession().isSecondaryTool(stack)) return 1;
        return i == Item.getItemFromBlock(Blocks.TORCH) ? 32 : 0;
    }

    static boolean isFiller(ItemStack s) {
        Item i = s.getItem();
        return i == Item.getItemFromBlock(Blocks.COBBLESTONE) || i == Item.getItemFromBlock(Blocks.DIRT)
                || i == Item.getItemFromBlock(Blocks.STONE) || i == Item.getItemFromBlock(Blocks.NETHERRACK);
    }

    private BlockPos stair(int index) {
        BlockPos p = top;
        for (int i = 0; i < index; i++) p = p.down().offset(SPIRAL[(startDir + i) & 3]);
        return p;
    }

    @Override
    protected void storeAndRest() {
        if (!climbOut()) { status = "store: up the shaft " + moveDebug(); return; }
        if (!quarry.exitPit()) { status = "store: climbing out " + moveDebug(); return; }
        super.storeAndRest();
    }

    @Override
    protected void fetchTool() {
        if (!climbOut()) { status = "fetchTool: up the shaft " + moveDebug(); return; }
        if (!quarry.exitPit()) { status = "fetchTool: climbing out"; return; }
        super.fetchTool();
    }

    @Override
    protected boolean leaveWorksite() {
        return climbOut() && quarry.exitPit();
    }

    /**
     * Back to the surface when leaving the shaft; true once out. Off screen it pops up at the top like in
     * the original; in sight of a player it walks up its own staircase, stair by stair.
     */
    boolean climbOut() {
        if (top == null || !underground) return true;
        if (!world.isBlockLoaded(top)) { underground = false; return true; }
        if (v.unobserved()) {
            AxisAlignedBB to = v.getEntityBoundingBox().offset(top.getX() + 0.5 - v.posX, top.getY() + 1 - v.posY, top.getZ() + 0.5 - v.posZ);
            if (world.getCollisionBoxes(v, to).isEmpty()) {
                clearMove();
                underground = false;
                v.setPositionAndUpdate(top.getX() + 0.5, top.getY() + 1, top.getZ() + 0.5);
                return true;
            }
        }
        if (walkShaft(0)) {
            underground = false;
            return true;
        }
        return false;
    }

    // --- walking the own staircase ------------------------------------------------------------------

    /** Number of walkway cells: the stairs 0..depth, then the tunnel cells 1..tunnel. */
    private int walkwayLength() {
        return depth + 1 + Math.max(0, tunnel);
    }

    /** Feet cell of walkway index k (stair k, or tunnel cell k - depth). */
    private BlockPos walkwayFeet(int k) {
        if (k <= depth) return stair(k).up();
        EnumFacing dir = SPIRAL[(startDir + depth) & 3];
        return stair(depth).offset(dir, k - depth).up();
    }

    /** Walkway index of a feet cell, or -1 when the cell is not on the walkway. */
    private int walkwayIndexOf(BlockPos feet) {
        int n = walkwayLength();
        for (int k = 0; k < n; k++) if (walkwayFeet(k).equals(feet)) return k;
        return -1;
    }

    /** Walkway cell the miner stands on (or next to: 1.6 blocks), -1 when it is not on its staircase. */
    private int walkwayIndexHere() {
        int n = walkwayLength();
        int best = -1;
        double bd = 2.6;
        for (int k = 0; k < n; k++) {
            BlockPos f = walkwayFeet(k);
            double dx = v.posX - (f.getX() + 0.5), dy = v.posY - f.getY(), dz = v.posZ - (f.getZ() + 0.5);
            // a stair lies one block under the next one of the turn above: the level counts double
            double d = dx * dx + dz * dz + 2.0 * dy * dy;
            if (d < bd) { bd = d; best = k; }
        }
        return best;
    }

    private int shaftStepTarget = -1;
    private int shaftStepTicks;

    /**
     * Walks the own staircase to walkway index {@code target}: a few stairs per leg, every leg a short path
     * search (a single search over the whole spiral ran out of nodes at ~20 stairs: the miner stood at the
     * mouth of its shaft and did nothing). True once standing at the target.
     */
    private int committedLeg = -1, committedFor = -1, lastWalkTarget = -1;

    private boolean walkShaft(int target) {
        lastWalkTarget = target;
        BlockPos goal = walkwayFeet(target);
        if (standsAt(goal)) {
            shaftStepTarget = -1;
            committedLeg = -1;
            return true;
        }
        // a leg once chosen is walked to the end: recomputing "where am I" every tick flipped between "on the
        // stairs, go up" and "beside them, go to the nearest stair" (down) when it stood in an ore niche next to
        // the spiral - it froze there wiggling
        if (committedLeg >= 0 && committedFor == target) return legTo(committedLeg, committedLeg == target);
        committedLeg = -1;
        int here = walkwayIndexHere();
        // on its stairs below the mouth: it is in the shaft (the legs move on before they are ever "reached")
        if (here > 0 && v.posY < top.getY() + 0.5) underground = true;
        if (here < 0) {
            // off the staircase (on the surface, fell into a cave): the path search to the nearest stair end
            int entry = target;
            if (underground) {
                // somewhere down there: the walkway cell nearest to it
                double bd = Double.MAX_VALUE;
                for (int k = 0, n = walkwayLength(); k < n; k++) {
                    double d = v.getDistanceSqToCenter(walkwayFeet(k));
                    if (d < bd) { bd = d; entry = k; }
                }
            } else {
                entry = 0;
            }
            return legTo(entry, entry == target);
        }
        if (here == target) {
            // on it but not quite centred: the last bit straight
            clearMove();
            v.getMoveHelper().setMoveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 0.5D);
            return false;
        }
        int step = Integer.signum(target - here) * Math.min(3, Math.abs(target - here));
        return legTo(here + step, here + step == target);
    }

    /** One leg of {@link #walkShaft}: to walkway index k. */
    private boolean legTo(int k, boolean last) {
        BlockPos feet = walkwayFeet(k);
        if (k != shaftStepTarget) {
            shaftStepTarget = k;
            shaftStepTicks = 0;
        }
        committedLeg = k;
        committedFor = lastWalkTarget;
        if (goTo(feet, last ? 0.6 : 0.9)) {
            if (feet.getY() < top.getY() + 1) underground = true;
            shaftStepTicks = 0;
            committedLeg = -1;
            return last && standsAt(feet);
        }
        if (isUnreachable(feet) || shaftStepTicks > 200) committedLeg = -1; // that leg failed: look again
        // a few stairs in 15 seconds is plenty: a stair broke, gravel fell in. The path search digs and
        // builds where the job may (own shaft); off screen it is put there instead
        if (!underground && k == 0 && isUnreachable(feet)) {
            // the way back to the own shaft mouth is gone (fell down the slope, the mouth was walled in)
            abandonShaft("no way to the mouth");
            return false;
        }
        if (++shaftStepTicks > 300 && v.unobserved()) {
            teleport(feet);
            shaftStepTicks = 0;
        }
        return false;
    }

    static final java.util.function.Predicate<ItemStack> SHOVEL =
            com.electrifiedded.helpfulvillagers.entity.Profession.MINER::isSecondaryTool;
    private int shovelCheck = 100;
    private boolean fetchingShovel;
    private int shovelTrip;
    /** world time before which no new trip for a shovel is made (the last one failed) */
    private long shovelRetryAt;

    /** The trip for the shovel did not work out (chest out of reach, someone took it): try again in 5 minutes. */
    void shovelTripFailed() {
        shovelRetryAt = world.getTotalWorldTime() + 6000;
    }

    /** A shovel lies in a village chest and the miner has none: worth a trip (dirt and gravel go 4x faster). */
    boolean shovelWaiting() {
        if (v.inventory.isMainFull() || v.inventory.find(SHOVEL) >= 0 || SHOVEL.test(v.getHeldItemMainhand())) return false;
        if (--shovelCheck > 0) return false;
        shovelCheck = 200;
        if (world.getTotalWorldTime() < shovelRetryAt) return false;
        return v.village() != null && v.hall() != null && v.village().findInChests(world, SHOVEL, v.hall(), v.getPosition()) != null;
    }

    @Override
    protected void work() {
        // a shovel turned up at home: out of the shaft and get it first
        if (!quarry.assigned() && (fetchingShovel || shovelWaiting())) {
            fetchingShovel = true;
            status = "fetch shovel";
            if (!climbOut()) return;
            boolean got = v.inventory.find(SHOVEL) >= 0 || SHOVEL.test(v.getHeldItemMainhand()) || fetchSupply(SHOVEL, 1, false);
            if (got || ++shovelTrip > 1200 || stuckFor(100)) {
                if (!got) shovelTripFailed();
                fetchingShovel = false;
                shovelTrip = 0;
            }
            return;
        }
        if (quarry.assigned() && underground && top != null) {
            // called to a quarry while deep in the own shaft: up the stairs first
            status = "to the quarry: up the shaft " + moveDebug();
            climbOut();
            return;
        }
        if (quarry.tick()) return;
        if (top == null) {
            status = "find site d" + searchDistance + " " + explore;
            findSite();
            return;
        }
        if (!vein.isEmpty()) {
            status = "vein " + vein.size() + " at " + top + " d" + depth;
            mineVein();
            return;
        }
        status = (tunnel < 0 ? "stair " + depth : "tunnel " + tunnel) + " at " + top + " under=" + underground;
        if (tunnel < 0) digStair();
        else digTunnel();
    }

    private void findSite() {
        if (explore == null) explore = exploreTarget(searchDistance);
        if (goTo(explore, 3.0) || isStuck()) {
            // the block it really stands on (the height map put shafts on cliff tops and tree crowns above it,
            // where it could not get back to)
            BlockPos feet = v.getPosition().down();
            BlockPos ground = v.onGround && world.getBlockState(feet).getMaterial().isSolid() ? feet
                    : world.getHeight(v.getPosition()).down();
            if (Math.abs(ground.getY() + 1 - v.posY) > 1.5) ground = null;
            if (ground != null && goodSite(ground)) {
                top = ground;
                startDir = v.getRNG().nextInt(4);
                depth = 0;
                tunnel = -1;
                searchDistance = 10;
            } else {
                searchDistance = Math.min(80, searchDistance + 8);
            }
            explore = null;
        }
    }

    private boolean goodSite(BlockPos ground) {
        if (v.village() != null && v.village().isInside(ground.getX(), ground.getY(), ground.getZ())) return false;
        for (BlockPos p : BlockPos.getAllInBoxMutable(ground.add(-2, -3, -2), ground.add(2, 0, 2))) {
            if (world.getBlockState(p).getMaterial().isLiquid()) return false;
        }
        IBlockState s = world.getBlockState(ground);
        return s.getMaterial().isSolid() && !(s.getBlock() instanceof BlockFalling);
    }

    private boolean hazard(BlockPos p) {
        IBlockState s = world.getBlockState(p);
        return s.getMaterial().isLiquid() || s.getBlock() == Blocks.BEDROCK || s.getBlockHardness(world, p) < 0;
    }

    private void digStair() {
        BlockPos next = stair(depth + 1);
        if (next.getY() <= ModConfig.minerTargetY || hazard(next) || hazard(next.down())) {
            tunnel = 0;
            return;
        }
        BlockPos stand = stair(depth);
        if (depth == 0 && !world.getBlockState(stand).getMaterial().blocksMovement()) {
            // the shaft mouth is gone (dug away, never solid): look for another site
            top = null;
            return;
        }
        if (!reach(stand.up())) return;
        for (int h = 3; h >= 1; h--) {
            BlockPos head = next.up(h);
            if (isFloor(head)) continue;
            if (hazard(head)) { tunnel = 0; return; }
            if (!world.isAirBlock(head)) { dig(head); return; }
        }
        if (!solidFloor(next)) return;
        depth++;
        shaftStalls = 0;
        scanForOre(next);
        if (depth % 6 == 0) placeTorch(next.up());
    }

    /** Makes sure a stair can be stood on; fills holes with cobble/dirt from the bag. */
    private boolean solidFloor(BlockPos p) {
        IBlockState s = world.getBlockState(p);
        if (s.getMaterial().isSolid() && !(s.getBlock() instanceof BlockFalling)) return true;
        if (s.getBlock() instanceof BlockFalling) { dig(p); return false; }
        if (!placeFiller(p)) {
            // nothing to build with: stop here and use the tunnel instead
            tunnel = 0;
            return false;
        }
        return true;
    }

    boolean placeFiller(BlockPos p) {
        // cobblestone first, then dirt, then whatever else fills a hole
        int slot = v.inventory.find(s -> s.getItem() == Item.getItemFromBlock(Blocks.COBBLESTONE));
        if (slot < 0) slot = v.inventory.find(s -> s.getItem() == Item.getItemFromBlock(Blocks.DIRT));
        if (slot < 0) slot = v.inventory.find(MinerJob::isFiller);
        if (slot < 0) return false;
        ItemStack fill = v.inventory.getStackInSlot(slot);
        world.setBlockState(p, ((ItemBlock) fill.getItem()).getBlock().getStateFromMeta(fill.getMetadata()));
        v.inventory.decrStackSize(slot, 1);
        v.swing();
        return true;
    }

    private int shaftTicks;
    /** set once the miner has been in its shaft or tunnel, cleared when it is back on the surface */
    private boolean underground;

    /** Feet exactly on the given stair / tunnel cell (not "somewhere near", which left it a stair above). */
    private boolean standsAt(BlockPos feet) {
        return Math.abs(v.posX - (feet.getX() + 0.5)) < 0.45 && Math.abs(v.posZ - (feet.getZ() + 0.5)) < 0.45
                && Math.abs(v.posY - feet.getY()) < 0.6;
    }

    /**
     * Gets the miner to its working spot (feet position). On the surface it walks to the shaft with the
     * pathfinder; inside the shaft it does not path at all (vanilla pathing in a 2x2 spiral is what got it
     * stuck on the stairs): it steps straight onto the next stair, and when that does not work within two
     * seconds, or it is on the wrong level, it is moved there ("climbing off screen" like the original).
     */
    private boolean reach(BlockPos feet) {
        if (standsAt(feet)) {
            shaftTicks = 0;
            shaftStepTarget = -1;
            if (feet.getY() < top.getY() + 1) underground = true;
            clearMove();
            return true;
        }
        double dx = v.posX - (top.getX() + 0.5), dz = v.posZ - (top.getZ() + 0.5);
        // near the mouth means near it in height too: a miner that fell off a cliff next to its shaft is not in it
        boolean inShaft = underground || (dx * dx + dz * dz < 16 && v.posY < top.getY() + 2.5 && v.posY > top.getY() - 0.5)
                || walkwayIndexHere() > 0;
        if (!inShaft) {
            // still on the way from the village: walk to the shaft mouth first; off screen it skips the walk
            shaftTicks = 0;
            if (goTo(top.up(), 2.0)) return false;
            if (isUnreachable(top.up())) { abandonShaft("mouth out of reach"); return false; }
            if (stuckFor(600) && v.unobserved()) teleport(feet);
            return false;
        }
        int target = walkwayIndexOf(feet);
        if (target >= 0) {
            // down (or up) its own spiral, stair by stair
            if (walkShaft(target)) {
                shaftTicks = 0;
                return true;
            }
        } else if (goTo(feet, 0.75)) {
            v.getMoveHelper().setMoveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0.5D);
        }
        // nothing at all for a minute: off screen it is put there; in sight it keeps trying, and the stall
        // watchdog gives the shaft up after two minutes
        if (++shaftTicks > 1200 && v.unobserved()) teleport(feet);
        return false;
    }

    private void teleport(BlockPos feet) {
        shaftTicks = 0;
        clearMove();
        net.minecraft.util.math.AxisAlignedBB to = v.getEntityBoundingBox()
                .offset(feet.getX() + 0.5 - v.posX, feet.getY() - v.posY, feet.getZ() + 0.5 - v.posZ);
        if (world.getCollisionBoxes(v, to).isEmpty()) {
            if (feet.getY() < top.getY() + 1) underground = true;
            v.setPositionAndUpdate(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
        }
    }

    /** Whether the block is part of the walkway (a stair or the tunnel floor) and must stay solid. */
    private boolean isFloor(BlockPos p) {
        BlockPos s = top;
        for (int i = 0; i <= depth + 1; i++) {
            if (s.equals(p)) return true;
            s = s.down().offset(SPIRAL[(startDir + i) & 3]);
        }
        if (tunnel >= 0) {
            BlockPos start = stair(depth);
            EnumFacing dir = SPIRAL[(startDir + depth) & 3];
            for (int t = 1; t <= tunnel + 1; t++) if (start.offset(dir, t).equals(p)) return true;
        }
        return false;
    }

    private void digTunnel() {
        if (tunnel >= TUNNEL_LENGTH) {
            // this mine is done: back up, then look for a new site
            if (!climbOut()) return;
            top = null;
            return;
        }
        BlockPos start = stair(depth);
        EnumFacing dir = SPIRAL[(startDir + depth) & 3];
        BlockPos floor = start.offset(dir, tunnel + 1);
        if (hazard(floor) || hazard(floor.up()) || hazard(floor.up(2)) || hazard(floor.up(3))) {
            tunnel = TUNNEL_LENGTH;
            return;
        }
        BlockPos stand = tunnel == 0 ? start.up() : start.offset(dir, tunnel).up();
        if (!reach(stand)) return;
        for (int h = 2; h >= 1; h--) {
            BlockPos b = floor.up(h);
            if (!world.isAirBlock(b)) { dig(b); return; }
        }
        if (!solidFloor(floor)) return;
        tunnel++;
        shaftStalls = 0;
        scanForOre(floor.up());
        if (tunnel % 8 == 0) placeTorch(floor.up());
    }

    public static boolean isOre(IBlockState s) {
        Block b = s.getBlock();
        if (b == Blocks.AIR) return false;
        Item item = Item.getItemFromBlock(b);
        if (item == Item.getItemFromBlock(Blocks.AIR)) return b == Blocks.LIT_REDSTONE_ORE;
        ItemStack stack = new ItemStack(item, 1, b.damageDropped(s));
        if (stack.isEmpty()) return false;
        for (int id : OreDictionary.getOreIDs(stack)) {
            if (OreDictionary.getOreName(id).startsWith("ore")) return true;
        }
        return false;
    }

    private void scanForOre(BlockPos around) {
        for (BlockPos p : BlockPos.getAllInBoxMutable(around.add(-2, -2, -2), around.add(2, 3, 2))) {
            if (isOre(world.getBlockState(p))) {
                collectVein(p.toImmutable());
                if (!vein.isEmpty()) return;
            }
        }
    }

    private void collectVein(BlockPos start) {
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> q = new ArrayDeque<>();
        q.add(start);
        seen.add(start);
        while (!q.isEmpty() && vein.size() < 48) {
            BlockPos p = q.poll();
            vein.add(p);
            for (EnumFacing f : EnumFacing.values()) {
                BlockPos n = p.offset(f);
                if (seen.add(n) && isOre(world.getBlockState(n))) q.add(n);
            }
        }
    }

    private BlockPos veinBlock;
    private int veinTicks;

    private void mineVein() {
        BlockPos p = vein.get(0);
        if (!p.equals(veinBlock)) {
            veinBlock = p;
            veinTicks = 0;
        }
        // the flood fill follows a vein further than an arm reaches from the stair (dig() refuses anything
        // beyond 6 blocks: the miner stood there for ever); and no block is worth more than 20 seconds
        if (!isOre(world.getBlockState(p)) || v.getDistanceSqToCenter(p) > 4.5 * 4.5 || ++veinTicks > 400) {
            vein.remove(0);
            return;
        }
        // don't open up lava or water pockets
        for (EnumFacing f : EnumFacing.values()) {
            if (world.getBlockState(p.offset(f)).getMaterial().isLiquid()) { vein.remove(0); return; }
        }
        // ore that is part of the walkway is only taken when the hole can be patched right away
        boolean floor = top != null && isFloor(p);
        if (floor && v.inventory.find(MinerJob::isFiller) < 0) { vein.remove(0); return; }
        // a pickaxe too weak for this ore would only destroy it
        if (!com.electrifiedded.archaiclib.world.DigSafety.canHarvest(world.getBlockState(p), v.getHeldItemMainhand())) {
            vein.remove(0);
            return;
        }
        if (dig(p)) {
            if (floor) placeFiller(p);
            vein.remove(0);
            v.setPickupRadius(3);
        }
    }

    private void placeTorch(BlockPos air) {
        int slot = v.inventory.find(s -> s.getItem() == Item.getItemFromBlock(Blocks.TORCH));
        if (slot < 0) return;
        for (EnumFacing f : EnumFacing.Plane.HORIZONTAL) {
            BlockPos wall = air.offset(f);
            if (world.isAirBlock(air) && world.isSideSolid(wall, f.getOpposite())) {
                world.setBlockState(air, Blocks.TORCH.getDefaultState().withProperty(net.minecraft.block.BlockTorch.FACING, f.getOpposite()));
                v.inventory.decrStackSize(slot, 1);
                return;
            }
        }
    }

    @Override
    protected void onStall() {
        super.onStall();
        shaftTicks = 0;
        shaftStepTarget = -1;
        committedLeg = -1;
        // twice two minutes without getting anywhere at this shaft: a new one is better than standing there
        if (top != null && ++shaftStalls >= 2) {
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[miner] {} gives up shaft {} (depth {}, tunnel {})", v.getEntityId(), top, depth, tunnel);
            if (climbOut()) {
                top = null;
                vein.clear();
            }
            shaftStalls = 0;
        }
    }

    private int shaftStalls;

    /** Gives the own shaft up (from the surface): a new site is looked for next to where the miner stands. */
    private void abandonShaft(String why) {
        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[miner] {} abandons shaft {} (depth {}): {}", v.getEntityId(), top, depth, why);
        clearMove();
        top = null;
        vein.clear();
        underground = false;
        explore = null;
        searchDistance = 4;
        committedLeg = -1;
        shaftStalls = 0;
    }

    /** Debug/tests: start a shaft at {@code ground}. */
    public void forceSite(BlockPos ground, boolean under) {
        clearMove();
        top = ground;
        depth = 0;
        tunnel = -1;
        vein.clear();
        underground = under;
        committedLeg = -1;
    }

    public String testState() {
        return "top=" + (top == null ? "none" : top.getX() + "," + top.getY() + "," + top.getZ()) + " depth=" + depth + " tunnel=" + tunnel + " under=" + underground;
    }

    @Override
    public NBTTagCompound write() {
        NBTTagCompound t = new NBTTagCompound();
        if (top != null) t.setTag("Top", NBTUtil.createPosTag(top));
        t.setInteger("Dir", startDir);
        t.setInteger("Depth", depth);
        t.setInteger("Tunnel", tunnel);
        t.setBoolean("Under", underground);
        if (quarry.markerPos != null) t.setTag("Quarry", NBTUtil.createPosTag(quarry.markerPos));
        if (quarry.holdPos != null) t.setTag("QuarryHold", NBTUtil.createPosTag(quarry.holdPos));
        return t;
    }

    @Override
    public void read(NBTTagCompound t) {
        top = t.hasKey("Top") ? NBTUtil.getPosFromTag(t.getCompoundTag("Top")) : null;
        startDir = t.getInteger("Dir") & 3;
        depth = t.getInteger("Depth");
        tunnel = t.hasKey("Tunnel") ? t.getInteger("Tunnel") : -1;
        underground = t.getBoolean("Under");
        quarry.markerPos = t.hasKey("Quarry") ? NBTUtil.getPosFromTag(t.getCompoundTag("Quarry")) : null;
        quarry.holdPos = t.hasKey("QuarryHold") ? NBTUtil.getPosFromTag(t.getCompoundTag("QuarryHold"))
                : quarry.markerPos;
    }
}
