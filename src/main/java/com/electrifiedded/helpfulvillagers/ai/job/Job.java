package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.init.Enchantments;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** Behaviour of one job. Driven every tick by {@link com.electrifiedded.helpfulvillagers.ai.AIWork}. */
public abstract class Job {

    protected final EntityHelpfulVillager v;
    protected final World world;
    /** what the job did last tick (debug) */
    public String status = "-";

    // movement bookkeeping
    private BlockPos moveTarget;
    private double bestDist;
    private int stuckTicks;
    private int repathTicks;

    // digging bookkeeping
    private BlockPos digPos;
    private int digTicks;
    private int digNeeded;

    protected Job(EntityHelpfulVillager v) {
        this.v = v;
        this.world = v.world;
    }

    public static Job create(EntityHelpfulVillager v, Profession p) {
        switch (p) {
            case LUMBERJACK: return new LumberjackJob(v);
            case FARMER: return new FarmerJob(v);
            case MINER: return new MinerJob(v);
            case FISHERMAN: return new FishermanJob(v);
            case RANCHER: return new RancherJob(v);
            case SOLDIER:
            case ARCHER: return new GuardJob(v);
            case MERCHANT: return new MerchantJob(v);
            case CRAFTER: return new CrafterJob(v);
            case BUILDER: return new BuilderJob(v);
            default: return new IdleJob(v);
        }
    }

    public Profession profession() {
        return v.getJob();
    }

    public abstract boolean shouldRun();

    public abstract void tick();

    /** AI task interrupted (leader, combat, child...). */
    public void pause() {
        clearMove();
        cancelDig();
    }

    /** Job is being replaced or the villager died. */
    public void stop() {
        pause();
    }

    public void onNewDay() {}

    /** Falls are cut to a short drop (miners in their pit, builders on scaffolding and in wells). */
    public boolean softLanding() {
        return false;
    }

    /** Burned by lava or fire. True cancels the damage (the job got the villager out in time). */
    public boolean onHazard(net.minecraft.util.DamageSource source, float amount) {
        return false;
    }

    /** Whether a drop of a block this job broke goes into the bag (false: it is thrown away). */
    protected boolean acceptDrop(ItemStack drop) {
        return true;
    }

    public NBTTagCompound write() {
        return new NBTTagCompound();
    }

    public void read(NBTTagCompound tag) {}

    // --- movement -------------------------------------------------------------------------------------

    /** Targets that could not be reached lately, with the world time until which they are skipped. */
    private final java.util.Map<BlockPos, Long> unreachable = new java.util.HashMap<>();
    private int spotAttempt;
    private int giveUpsAtStart;

    /** Walks toward {@code pos}; true once within {@code reach} blocks. */
    protected boolean goTo(BlockPos pos, double reach) {
        if (v.isNear(pos, reach)) {
            clearMove();
            escaping = false;
            return true;
        }
        // trapped underground and no way found (no tools, nothing to build with): the old staircase/pillar escape
        if (escaping) {
            if (escapeStep(pos)) return false;
            escaping = false;
            stuckTicks = 0;
            moveTarget = null;
        }
        com.electrifiedded.archaiclib.ai.path.PathAgent agent = agent();
        if (!pos.equals(moveTarget) || reach != moveReach) {
            moveTarget = pos;
            moveReach = reach;
            stuckTicks = 0;
            v.getNavigator().clearPath();
            agent.setGoal(com.electrifiedded.archaiclib.ai.path.Goal.near(pos, Math.max(reach, 0.72)), speed());
        }
        agent.setSpeed(speed());
        v.getNavigator().clearPath();
        if (stuckTicks > 30 && hopOffFence(pos)) { agent.clear(); moveTarget = null; return false; }
        agent.tick();
        switch (agent.state()) {
            case SEARCHING:
                // a long search is no being stuck, but one that never gets anywhere (restarted again and
                // again) is
                stuckTicks = agent.idleTicks() > 600 ? agent.idleTicks() - 500 : Math.min(stuckTicks + 1, 100);
                break;
            case MOVING:
                stuckTicks = agent.idleTicks();
                break;
            case DONE:
                // at the end of the path but not quite within reach (a very small reach): the last bit straight
                if (stuckTicks > 40 && v.isNear(pos, reach + Math.min(0.5, reach * 0.5))) {
                    // as close as the cell grid gets: good enough (the old code planned again and again here)
                    clearMove();
                    return true;
                }
                v.getMoveHelper().setMoveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, speed());
                if (++stuckTicks > 80) {
                    // the plan says "there", the body says no: give the target up instead of pushing forever
                    markUnreachable(pos, 1200);
                    stuckTicks = 201;
                    com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[move] {} path end but not at {} (at {})", v.getEntityId(), pos, v.getPosition());
                }
                break;
            case FAILED:
            default:
                if (stuckTicks < 101) {
                    stuckTicks = 101;
                    markUnreachable(pos, 1200);
                    com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[move] {} no way to {} from {}: {}", v.getEntityId(), pos, v.getPosition(), agent.debug());
                    if (trappedBelow(pos)) {
                        escaping = true;
                        pillarBase = null;
                        escapeSteps = 0;
                        escapeDir = null;
                    }
                } else if (++stuckTicks == 500 && !escaping) {
                    // twenty seconds of "no way" to the same target: the job must choose something else (callers
                    // that just kept asking for the same place froze the villager until the 2-minute watchdog)
                    com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[move] {} gives up on {} ({})", v.getEntityId(), pos, status);
                    giveUpPending = true;
                }
        }
        return false;
    }

    private double moveReach;
    /** set by goTo after twenty seconds of "no way": the job's tick runs onStall before the next work step */
    protected boolean giveUpPending;

    /** Walks toward {@code pos} with this job's path rules (for craft trips and other callers outside the job). */
    public boolean walkTo(BlockPos pos, double reach) {
        return goTo(pos, reach);
    }

    /** The current walk has been getting nowhere for {@code ticks} ticks (or the target is known unreachable). */
    public boolean walkFailed(BlockPos pos, int ticks) {
        return stuckFor(ticks) || isUnreachable(pos) && stuckFor(100);
    }
    private com.electrifiedded.archaiclib.ai.path.PathAgent agent;

    /** The path follower of this job (digging and building only what this job may touch). */
    protected com.electrifiedded.archaiclib.ai.path.PathAgent agent() {
        if (agent == null) agent = new com.electrifiedded.archaiclib.ai.path.PathAgent(v, pathRules(), pathHooks());
        return agent;
    }

    private com.electrifiedded.archaiclib.ai.path.PathRules pathRules() {
        return new com.electrifiedded.archaiclib.ai.path.PathRules() {
            @Override
            public double breakCost(World w, BlockPos p, IBlockState s) {
                float hard = s.getBlockHardness(w, p);
                // stone without a pickaxe would take forever: skip the costly checks right away
                if (hard > 0.8F && !inWorkArea(p) && com.electrifiedded.archaiclib.world.ToolChoice.speed(v.getHeldItemMainhand(), s) <= 1.0F) {
                    return com.electrifiedded.archaiclib.ai.path.PathCosts.INF;
                }
                if (!mayBreakInWay(p)) return com.electrifiedded.archaiclib.ai.path.PathCosts.INF;
                return digTime(s, p) + com.electrifiedded.archaiclib.ai.path.PathCosts.BREAK_EXTRA;
            }

            // the same cells are asked again and again during one search (each check reads 125 blocks)
            private final java.util.HashMap<Long, Double> placeMemo = new java.util.HashMap<>();
            private long placeMemoTime = -1;

            @Override
            public double placeCost(World w, BlockPos p, boolean pillar) {
                long now = w.getTotalWorldTime();
                if (now - placeMemoTime > 40 || placeMemo.size() > 20000) {
                    placeMemo.clear();
                    placeMemoTime = now;
                }
                long key = p.toLong() * 2 + (pillar ? 1 : 0);
                Double memo = placeMemo.get(key);
                if (memo != null) return memo;
                double c = placeCostNow(w, p, pillar);
                placeMemo.put(key, c);
                return c;
            }

            private double placeCostNow(World w, BlockPos p, boolean pillar) {
                if (!mayPlaceInWay(p)) return com.electrifiedded.archaiclib.ai.path.PathCosts.INF;
                if (!inWorkArea(p) && !scaffoldOk(p) && !com.electrifiedded.archaiclib.ai.TerrainAssist.isHarmlessPlacement(w, p, !pillar)) {
                    return com.electrifiedded.archaiclib.ai.path.PathCosts.INF;
                }
                return com.electrifiedded.archaiclib.ai.path.PathCosts.PLACE;
            }

            @Override
            public int placeBudget() {
                return v.inventory.count(MinerJob::isFiller);
            }

            @Override
            public int maxFall() {
                return softLanding() ? 6 : 3;
            }
        };
    }

    private com.electrifiedded.archaiclib.ai.path.PathAgent.Hooks pathHooks() {
        return new com.electrifiedded.archaiclib.ai.path.PathAgent.Hooks() {
            @Override
            public boolean dig(BlockPos p) {
                status = "path: dig " + p.getX() + "," + p.getY() + "," + p.getZ();
                return Job.this.dig(p);
            }

            @Override
            public boolean place(BlockPos p) {
                if (!com.electrifiedded.archaiclib.ai.TerrainAssist.canPlaceAt(v, p) && !world.isAirBlock(p)) return false;
                if (!placeFromBag(p)) return false;
                rememberPlaced(p);
                onHelperPlaced(p);
                return true;
            }

            @Override
            public void open(BlockPos p) {
                if (v.getDistanceSq(p.getX() + 0.5, p.getY(), p.getZ() + 0.5) < 6.0) v.smartNavigator().open(p);
            }
        };
    }

    // --- stall watchdog -------------------------------------------------------------------------------

    private BlockPos stallAnchor;
    private long lastProgress = -1;

    /** Something got done (a block broken, a chest emptied...). */
    protected void progressed() {
        lastProgress = world.getTotalWorldTime();
    }

    /**
     * Called every working tick: true when the villager has neither moved off its spot nor got anything done
     * for {@code ticks} ticks (the "frozen near the house" case). The caller then drops what it was after.
     */
    protected boolean stalled(int ticks) {
        long now = world.getTotalWorldTime();
        BlockPos at = v.getPosition();
        if (lastProgress < 0 || stallAnchor == null || at.distanceSq(stallAnchor) > 4) {
            stallAnchor = at;
            lastProgress = now;
            return false;
        }
        if (now - lastProgress < ticks) return false;
        lastProgress = now;
        com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[move] {} {} stalled at {}: {}", v.getEntityId(), profession(), at, status);
        return true;
    }

    /** Forgets the current goal after a stall: the job picks something else. */
    protected void onStall() {
        clearMove();
        cancelDig();
        escaping = false;
    }

    // --- climbing out of holes and caves -------------------------------------------------------------

    private boolean escaping;
    private int escapeSteps;
    private net.minecraft.util.EnumFacing escapeDir;
    private BlockPos escapeFrom;
    private int escapeTicks;
    private BlockPos pillarBase;

    /** Whether the villager is down in a hole or cave while the target is up on the surface (or far above). */
    protected boolean trappedBelow(BlockPos target) {
        BlockPos feet = v.getPosition();
        if (target.getY() < feet.getY() + 2) return false;
        // only under natural rock or earth: under a house, a tree or a platform there is a way round
        boolean rock = false;
        for (int y = 2; y < 12; y++) {
            IBlockState s = world.getBlockState(feet.up(y));
            if (s.getMaterial().blocksMovement()) {
                rock = com.electrifiedded.archaiclib.ai.TerrainAssist.isNaturalTerrain(s);
                break;
            }
        }
        if (!rock) return false;
        int surface = world.getHeight(feet).getY();
        return surface > feet.getY() + 2 || !world.canSeeSky(feet) && target.getY() > feet.getY() + 3;
    }

    /**
     * One tick of getting out on its own: up a pillar when the hole is open to the sky, else a staircase dug
     * into the rock (like a player would). False when out (or it cannot do anything more).
     */
    private boolean escapeStep(BlockPos target) {
        BlockPos feet = v.getPosition();
        if (feet.getY() >= target.getY() - 1 || world.canSeeSky(feet) && !trappedBelow(target) || escapeSteps > 160) return false;
        v.getNavigator().clearPath();
        status = "climbing out " + escapeSteps;
        if (!feet.equals(escapeFrom)) {
            escapeFrom = feet;
            escapeTicks = 0;
        } else if (++escapeTicks > 400) {
            // twenty seconds on the same spot: another direction
            escapeTicks = 0;
            escapeDir = null;
            escapeSteps += 4;
        }
        // open shaft above: pillar up with blocks from the bag
        if (pillarBase != null || openAbove(feet) && v.inventory.find(MinerJob::isFiller) >= 0) {
            if (v.onGround) {
                if (pillarBase != null && !world.isAirBlock(pillarBase)) escapeSteps++;
                pillarBase = feet;
                v.motionX = v.motionZ = 0;
                v.getJumpHelper().setJumping();
                return true;
            }
            if (v.posY >= pillarBase.getY() + 1.05 && world.isAirBlock(pillarBase)) {
                if (!placeFromBag(pillarBase)) pillarBase = null;
            } else if (v.motionY < 0 && v.posY < pillarBase.getY() + 0.2) {
                pillarBase = null;
            }
            return true;
        }
        if (escapeDir == null) escapeDir = pickEscapeDir(feet, target);
        if (escapeDir == null) return false;
        BlockPos front = feet.offset(escapeDir);
        BlockPos step = front.up();
        // room to jump: above the head, then the two cells of the next stair
        BlockPos[] clear = {feet.up(2), step.up(), step};
        for (BlockPos c : clear) {
            IBlockState s = world.getBlockState(c);
            if (!s.getMaterial().blocksMovement()) continue;
            if (!mayEscapeThrough(c, s)) { escapeDir = null; escapeSteps += 2; return true; }
            dig(c);
            return true;
        }
        // something to stand on for the next stair
        if (!world.getBlockState(front).getMaterial().blocksMovement()) {
            if (!placeFromBag(front)) { escapeDir = null; escapeSteps += 2; return true; }
        }
        v.getMoveHelper().setMoveTo(step.getX() + 0.5, step.getY(), step.getZ() + 0.5, speed());
        if (v.onGround) v.getJumpHelper().setJumping();
        if (v.posY >= step.getY() - 0.1 && v.getDistanceSq(step.getX() + 0.5, v.posY, step.getZ() + 0.5) < 0.5) {
            escapeSteps++;
            // a staircase turns every few steps so it stays inside the hill instead of running far away
            if (escapeSteps % 6 == 0) escapeDir = escapeDir.rotateY();
        }
        return true;
    }

    private boolean openAbove(BlockPos feet) {
        for (int y = 2; y < 40; y++) {
            BlockPos p = feet.up(y);
            if (world.getBlockState(p).getMaterial().blocksMovement()) return false;
            if (world.canSeeSky(p)) return true;
        }
        return false;
    }

    /** Toward the target first; any side with diggable rock and no liquid otherwise. */
    private net.minecraft.util.EnumFacing pickEscapeDir(BlockPos feet, BlockPos target) {
        net.minecraft.util.EnumFacing toward = net.minecraft.util.EnumFacing.getFacingFromVector(
                target.getX() - feet.getX(), 0, target.getZ() - feet.getZ());
        java.util.List<net.minecraft.util.EnumFacing> order = new java.util.ArrayList<>();
        order.add(toward);
        order.add(toward.rotateY());
        order.add(toward.rotateYCCW());
        order.add(toward.getOpposite());
        int start = v.getRNG().nextInt(4) == 0 ? 1 : 0;
        for (int k = 0; k < 4; k++) {
            net.minecraft.util.EnumFacing f = order.get((k + start) % 4);
            BlockPos step = feet.offset(f).up();
            boolean ok = true;
            for (BlockPos c : new BlockPos[]{feet.up(2), step, step.up(), step.up(2)}) {
                IBlockState s = world.getBlockState(c);
                if (s.getMaterial().isLiquid() || s.getMaterial().blocksMovement() && !mayEscapeThrough(c, s)) { ok = false; break; }
            }
            if (ok) return f;
        }
        return null;
    }

    /** Natural rock and earth (no houses, no machines, no liquid right behind it). */
    private boolean mayEscapeThrough(BlockPos p, IBlockState s) {
        if (s.getBlockHardness(world, p) < 0 || world.getTileEntity(p) != null) return false;
        if (!inWorkArea(p) && !com.electrifiedded.archaiclib.ai.TerrainAssist.isNaturalTerrain(s)) return false;
        for (net.minecraft.util.EnumFacing f : net.minecraft.util.EnumFacing.values()) {
            if (f == net.minecraft.util.EnumFacing.DOWN) continue;
            if (world.getBlockState(p.offset(f)).getMaterial().isLiquid()) return false;
        }
        return true;
    }

    public boolean isEscaping() {
        return escaping;
    }

    // --- getting unstuck: breaking and placing blocks in the way -------------------------------------

    private com.electrifiedded.archaiclib.ai.TerrainAssist.Step shapeStep;
    private int shapeTicks;
    private int shapeCount;
    private static final int MAX_SHAPES = 24;

    /** Where the next step leads: the current path point, else the target's stand spot. */
    private BlockPos pathTarget(BlockPos pos) {
        net.minecraft.pathfinding.Path p = v.getNavigator().getPath();
        if (p != null && !p.isFinished()) {
            net.minecraft.pathfinding.PathPoint pt = p.getPathPointFromIndex(p.getCurrentPathIndex());
            BlockPos n = new BlockPos(pt.x, pt.y, pt.z);
            if (n.distanceSq(v.getPosition()) <= 4) return n;
        }
        return v.standSpot(pos, spotAttempt);
    }

    /**
     * One step of clearing the way toward {@code target} (feet position): breaks the block that stops the
     * jump or the walk (ceiling over the head, the block in front), places a step, a bridge or a pillar from
     * the bag. True while busy with it this tick.
     */
    protected boolean unstick(BlockPos target) {
        com.electrifiedded.archaiclib.ai.TerrainAssist.Step st = shapeStep;
        if (st == null || --shapeTicks <= 0) {
            if (shapeCount >= MAX_SHAPES) return false;
            st = com.electrifiedded.archaiclib.ai.TerrainAssist.plan(v, target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
            if (st.isNone()) { shapeStep = null; return false; }
            // a block it may not touch (the village floor, a house): nothing to do here, no retrying every tick
            if (st.kind == com.electrifiedded.archaiclib.ai.TerrainAssist.Kind.BREAK && !mayBreakInWay(st.pos)) {
                shapeStep = null;
                shapeCount++;
                return false;
            }
            // building only toward something close: no staircases into the sky toward an unreachable target
            if (st.kind != com.electrifiedded.archaiclib.ai.TerrainAssist.Kind.BREAK
                    && (Math.abs(target.getY() - v.posY) > 4 || v.getDistanceSq(target.getX() + 0.5, v.posY, target.getZ() + 0.5) > 36)) {
                shapeStep = null;
                return false;
            }
            // outside its own work site a block is only put down when there really is no walkable way, and
            // never where it could spoil something built (in front of a door, on a house floor or a road)
            if (st.kind != com.electrifiedded.archaiclib.ai.TerrainAssist.Kind.BREAK && !inWorkArea(st.pos)
                    && (!com.electrifiedded.archaiclib.ai.TerrainAssist.isHarmlessPlacement(world, st.pos,
                            st.kind != com.electrifiedded.archaiclib.ai.TerrainAssist.Kind.PILLAR)
                        || walkable(target))) {
                shapeStep = null;
                shapeCount++;
                return false;
            }
            shapeStep = st;
            shapeTicks = 240;
            shapeCount++;
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[move] {} unstick {} toward {} at {}", v.getEntityId(), st, target, v.getPosition());
        }
        switch (st.kind) {
            case BREAK: {
                if (!mayBreakInWay(st.pos)) { shapeStep = null; return false; }
                // pushed away meanwhile (a mob, the water): no digging from afar, plan again from here
                if (v.getDistanceSq(st.pos.getX() + 0.5, st.pos.getY() + 0.5 - v.getEyeHeight(), st.pos.getZ() + 0.5) > 4.5 * 4.5) {
                    cancelDig();
                    shapeStep = null;
                    return false;
                }
                status = "unstick: dig " + st.pos.getX() + "," + st.pos.getY() + "," + st.pos.getZ();
                v.getNavigator().clearPath();
                if (dig(st.pos)) shapeStep = null;
                return true;
            }
            case PLACE: {
                shapeStep = null;
                if (!mayPlaceInWay(st.pos)) return false;
                if (!com.electrifiedded.archaiclib.ai.TerrainAssist.canPlaceAt(v, st.pos) || !placeFromBag(st.pos)) return false;
                rememberPlaced(st.pos);
                status = "unstick: place";
                return true;
            }
            case PILLAR: {
                if (v.inventory.find(MinerJob::isFiller) < 0 || !mayPlaceInWay(st.pos)) { shapeStep = null; return false; }
                status = "unstick: pillar";
                v.getNavigator().clearPath();
                if (v.onGround && v.posY < st.pos.getY() + 0.5) {
                    v.getJumpHelper().setJumping();
                    return true;
                }
                if (v.posY >= st.pos.getY() + 1.0) {
                    if (placeFromBag(st.pos)) rememberPlaced(st.pos);
                    shapeStep = null;
                }
                return true;
            }
            default:
                shapeStep = null;
                return false;
        }
    }

    /** The pathfinder finds a full walk to {@code target} (being stuck is then a matter of steering, not terrain). */
    private boolean walkable(BlockPos target) {
        net.minecraft.pathfinding.Path p = v.getNavigator().getPathToPos(target);
        net.minecraft.pathfinding.PathPoint end = p == null ? null : p.getFinalPathPoint();
        return end != null && target.distanceSq(end.x, end.y, end.z) <= 2.0;
    }

    /** Whether this job may break {@code p} to get through: natural terrain, or anything in its work area. */
    protected boolean mayBreakInWay(BlockPos p) {
        IBlockState s = world.getBlockState(p);
        if (s.getBlockHardness(world, p) < 0 || world.getTileEntity(p) != null) return false;
        // never what a torch, door, sign or marker hangs on
        if (com.electrifiedded.archaiclib.ai.TerrainAssist.supportsSomething(world, p)) return false;
        if (inWorkArea(p)) return true;
        // own helper blocks: only once they have stood a while - taking a step away right after putting it
        // there made the next plan put it back (place, break, place, break...)
        Long placed = placedInWay.get(p);
        if (placed != null) return world.getTotalWorldTime() - placed > 600;
        if (!com.electrifiedded.archaiclib.ai.TerrainAssist.isNaturalTerrain(s)) return false;
        // outside its work area: never the floor (no holes in the village), only underground (no tunnels
        // through hills and gardens): a low ceiling or a cave wall
        if (p.getY() < v.posY - 0.5 || world.canSeeSky(p.up())) return false;
        // stone without any pickaxe would take forever: dirt, sand, gravel by hand are fine
        return s.getBlockHardness(world, p) <= 0.8F || !v.getHeldItemMainhand().isEmpty() && v.getHeldItemMainhand().getDestroySpeed(s) > 1.0F;
    }

    /** Helper blocks this villager put down to get somewhere: it may always take them away again. */
    private final java.util.LinkedHashMap<BlockPos, Long> placedInWay = new java.util.LinkedHashMap<>();

    private void rememberPlaced(BlockPos p) {
        placedInWay.put(p.toImmutable(), world.getTotalWorldTime());
        if (placedInWay.size() > 64) placedInWay.remove(placedInWay.keySet().iterator().next());
    }

    /** A helper block the path put down (the builder books it as scaffolding to take down later). */
    protected void onHelperPlaced(BlockPos p) {}

    /** Temporary scaffolding is fine at {@code p} even where helper blocks normally are not (a building site). */
    protected boolean scaffoldOk(BlockPos p) {
        return false;
    }

    /** Whether a step, bridge or pillar block may be put at {@code p}. */
    protected boolean mayPlaceInWay(BlockPos p) {
        return true;
    }

    /** Blocks the job digs anyway (quarry pit, own shaft): may always be broken to get through. */
    protected boolean inWorkArea(BlockPos p) {
        return false;
    }

    /** Puts a cobble/dirt/stone block from the bag at {@code p}. */
    protected boolean placeFromBag(BlockPos p) {
        int slot = v.inventory.find(s -> s.getItem() == net.minecraft.item.Item.getItemFromBlock(net.minecraft.init.Blocks.COBBLESTONE));
        if (slot < 0) slot = v.inventory.find(s -> s.getItem() == net.minecraft.item.Item.getItemFromBlock(net.minecraft.init.Blocks.DIRT));
        if (slot < 0) slot = v.inventory.find(MinerJob::isFiller);
        if (slot < 0) return false;
        ItemStack fill = v.inventory.getStackInSlot(slot);
        IBlockState state = ((net.minecraft.item.ItemBlock) fill.getItem()).getBlock().getStateFromMeta(fill.getMetadata());
        world.setBlockState(p, state);
        world.playSound(null, p, state.getBlock().getSoundType(state, world, p, v).getPlaceSound(), net.minecraft.util.SoundCategory.BLOCKS, 1.0F, 0.8F);
        v.inventory.decrStackSize(slot, 1);
        v.swing();
        return true;
    }

    public String probeCells(BlockPos p) {
        return agent().probeCells(p.getX(), p.getY(), p.getZ());
    }

    /** /hvdebug path: a full search to {@code p} with this job's rules, printed. */
    public String probePath(BlockPos p) {
        return agent().probe(com.electrifiedded.archaiclib.ai.path.Goal.near(p, 1.0));
    }

    /** /hvdebug walk: walks to {@code p} with the job's own rules; true when there or given up. */
    public boolean debugWalk(BlockPos p) {
        boolean there = goTo(p, 1.0);
        status = "debug walk " + p.getX() + "," + p.getY() + "," + p.getZ() + " " + moveDebug();
        if (there || stuckFor(400)) {
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.info("[walk] {} {} at {}: {}", v.getEntityId(), there ? "arrived" : "gave up", v.getPosition(), moveDebug());
            return true;
        }
        return false;
    }

    /** Movement state for /hvdebug. */
    protected String moveDebug() {
        net.minecraft.pathfinding.Path p = v.getNavigator().getPath();
        String end = p == null || p.getFinalPathPoint() == null ? "none" : p.getFinalPathPoint().x + "," + p.getFinalPathPoint().y + "," + p.getFinalPathPoint().z;
        return "stuck=" + stuckTicks + " path=" + (agent == null ? "-" : agent.debug()) + (escaping ? " ESCAPE" + escapeSteps : "") + " shape=" + shapeStep + "/" + shapeCount + " giveUps=" + (v.smartNavigator().getGiveUps() - giveUpsAtStart) + " try=" + spotAttempt + " pathEnd=" + end;
    }

    public String moveDebugPublic() {
        return "target=" + moveTarget + " " + moveDebug();
    }

    /** Skip {@code pos} in searches for the next {@code ticks} ticks. */
    protected void markUnreachable(BlockPos pos, int ticks) {
        unreachable.put(pos.toImmutable(), world.getTotalWorldTime() + ticks);
        if (unreachable.size() > 64) {
            long now = world.getTotalWorldTime();
            unreachable.values().removeIf(t -> t < now);
        }
    }

    protected boolean isUnreachable(BlockPos pos) {
        Long until = unreachable.get(pos);
        if (until == null) return false;
        if (until < world.getTotalWorldTime()) {
            unreachable.remove(pos);
            return false;
        }
        return true;
    }

    /** True when the current goTo target has not been approached for a while. */
    /**
     * Standing on top of a fence, gate or wall (1.5 high): the path planner sees no way down and the villager
     * walked along the fence top for good. Step down to a free cell beside it, the one nearest the goal.
     */
    private boolean hopOffFence(BlockPos goal) {
        BlockPos below = new BlockPos(v.posX, v.posY - 0.6, v.posZ);
        net.minecraft.block.Block b = world.getBlockState(below).getBlock();
        if (!(b instanceof net.minecraft.block.BlockFence || b instanceof net.minecraft.block.BlockFenceGate
                || b instanceof net.minecraft.block.BlockWall)) return false;
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (net.minecraft.util.EnumFacing f : net.minecraft.util.EnumFacing.HORIZONTALS) {
            for (int dy = 0; dy >= -3; dy--) {
                BlockPos c = below.offset(f).up(dy);
                net.minecraft.block.Block fl = world.getBlockState(c.down()).getBlock();
                if (!v.canStandAt(c) || fl instanceof net.minecraft.block.BlockFence || fl instanceof net.minecraft.block.BlockWall
                        || fl instanceof net.minecraft.block.BlockFenceGate) continue;
                double d = c.distanceSq(goal);
                if (d < bd) { bd = d; best = c; }
                break;
            }
        }
        if (best == null) return false;
        v.setPositionAndUpdate(best.getX() + 0.5, best.getY(), best.getZ() + 0.5);
        stuckTicks = 0;
        return true;
    }

    protected boolean isStuck() {
        return stuckTicks > 100;
    }

    protected boolean stuckFor(int ticks) {
        return stuckTicks > ticks;
    }

    protected void clearMove() {
        moveTarget = null;
        stuckTicks = 0;
        v.getNavigator().clearPath();
        if (agent != null) agent.clear();
    }

    protected double speed() {
        return 0.6D;
    }

    // --- digging --------------------------------------------------------------------------------------

    /** Mines {@code pos} over time like a player with the held tool. True when the block is gone. */
    protected boolean dig(BlockPos pos) {
        return dig(pos, pos);
    }

    /** Fell a connected tree from its trunk; ordinary digging uses the target itself as the contact point. */
    protected boolean dig(BlockPos pos, BlockPos contact) {
        IBlockState state = world.getBlockState(pos);
        if (state.getBlock().isAir(state, world, pos)) {
            cancelDig();
            return true;
        }
        // never break a block out of reach: a fast walker that ran on, or a stale target, would otherwise
        // knock out something it does not stand at (with a fast tool before any other check catches it)
        if (v.getDistanceSqToCenter(contact) > 6.0 * 6.0) {
            cancelDig();
            return false;
        }
        if (pos.equals(digPos) && digState != null && state != digState) cancelDig(); // block changed: restart
        if (!pos.equals(digPos)) {
            cancelDig();
            digState = state;
            digPos = pos;
            digTicks = 0;
            chooseTool(state);
            digNeeded = digTime(state, pos);
        }
        v.getLookHelper().setLookPosition(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 30F, 30F);
        if (digTicks % 5 == 0) v.swing();
        digTicks++;
        world.sendBlockBreakProgress(v.getEntityId(), pos, Math.min(9, digTicks * 10 / Math.max(1, digNeeded)));
        if (digTicks < digNeeded) return false;
        harvest(pos);
        cancelDig();
        return true;
    }

    /**
     * Takes the best tool of the job out of the bag for this block (a miner switches to its shovel for dirt,
     * gravel and sand and back to the pickaxe for stone), like a player would.
     */
    protected void chooseTool(IBlockState state) {
        Profession p = profession();
        if (!p.needsTool()) return;
        java.util.List<ItemStack> c = new java.util.ArrayList<>();
        c.add(v.getHeldItemMainhand());
        for (int i = 0; i < com.electrifiedded.helpfulvillagers.entity.VillagerInventory.MAIN; i++) c.add(v.inventory.getStackInSlot(i));
        int best = com.electrifiedded.archaiclib.world.ToolChoice.best(c, state, s -> p.isTool(s) || p.isSecondaryTool(s));
        if (best > 0) v.inventory.equipTool(best - 1);
    }

    /** Digging state for /hvdebug. */
    protected String digDebug() {
        return digPos == null ? "-" : digPos.getX() + "," + digPos.getY() + "," + digPos.getZ() + " " + digTicks + "/" + digNeeded
                + " stall=" + (lastProgress < 0 ? -1 : world.getTotalWorldTime() - lastProgress);
    }

    private IBlockState digState;

    protected void cancelDig() {
        digState = null;
        if (digPos != null) world.sendBlockBreakProgress(v.getEntityId(), digPos, -1);
        digPos = null;
        digTicks = 0;
    }

    private int digTime(IBlockState state, BlockPos pos) {
        float hardness = state.getBlockHardness(world, pos);
        if (hardness < 0) return Integer.MAX_VALUE;
        float speed = com.electrifiedded.archaiclib.world.ToolChoice.speed(v.getHeldItemMainhand(), state);
        speed *= Math.max(0.1F, v.digSpeedFactor());
        return Math.max(4, Math.min(200, Math.round(hardness * 30F / speed)));
    }

    /** Breaks a block and puts its drops straight into the villager's bag. */
    protected void harvest(BlockPos pos) {
        IBlockState state = world.getBlockState(pos);
        Block block = state.getBlock();
        if (block.isAir(state, world, pos)) return;
        ItemStack tool = v.getHeldItemMainhand();
        int fortune = Math.max(0, EnchantmentHelper.getEnchantmentLevel(Enchantments.FORTUNE, tool) + v.fortuneBonus());
        NonNullList<ItemStack> drops = NonNullList.create();
        // like a player: stone without a pickaxe, obsidian without a diamond one gives nothing
        if (com.electrifiedded.archaiclib.world.DigSafety.canHarvest(state, tool)) block.getDrops(drops, world, pos, state, fortune);
        world.playEvent(2001, pos, Block.getStateId(state));
        world.setBlockToAir(pos);
        progressed();
        for (ItemStack d : drops) if (acceptDrop(d)) v.inventory.addOrDrop(d);
        if (state.getBlockHardness(world, pos) > 0) v.damageTool(1);
    }
}
