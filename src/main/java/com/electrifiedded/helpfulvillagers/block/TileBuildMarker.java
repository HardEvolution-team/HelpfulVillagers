package com.electrifiedded.helpfulvillagers.block;

import com.electrifiedded.archaiclib.structure.BlockItems;
import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.build.BlueprintStore;
import com.electrifiedded.helpfulvillagers.build.BuildSites;
import com.electrifiedded.helpfulvillagers.build.BuildTask;
import com.electrifiedded.helpfulvillagers.craft.RecipeIndex;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.item.ItemBlueprint;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * One building site: which blueprint (or a path) is built where, how far it got, who builds it. The task list
 * is worked out from the world every few seconds on the server and never saved; what is saved is the setting,
 * the progress flags and the temporary scaffolding the builders put up (so it is always taken down again).
 * <p>
 * Work goes in phases: clearing (dig what is in the way, top down), solid blocks bottom-up layer by layer
 * (with the foundation under the floor and path blocks), attached blocks (torches, doors, ladders, crops) once
 * what they hang on stands, liquids last, then the scaffolding comes down.
 */
public class TileBuildMarker extends TileEntity implements ITickable {

    public static final int F_SELECT = 0, F_TURN = 1, F_MIRROR = 2, F_UP = 3, F_SIDE = 4, F_LENGTH = 5, F_WIDTH = 6,
            F_BUILDERS = 7, F_PROJECTION = 8, F_PAUSE = 9, F_RESET = 10, F_FOUNDATION = 11, F_EJECT = 12;
    public static final int MAX_BUILDERS = 8;
    public static final int MAX_SHIFT = 16;
    public static final int MAX_PATH = 64;
    private static final int CLAIM_TIMEOUT = 200;
    private static final int RESCAN = 100;

    // --- settings (saved, synced) -------------------------------------------------------------------
    public String blueprintId = "hv:small_house";
    public ItemStack schema = ItemStack.EMPTY;
    public int turns;
    public boolean mirror;
    public int up;
    public int side;
    public int pathLength = 16;
    public int pathWidth = 3;
    public int maxBuilders = MAX_BUILDERS;
    public boolean projection = true;
    public boolean paused;
    public boolean foundation = true;

    // --- progress (saved, synced) -------------------------------------------------------------------
    public boolean started;
    public boolean finished;
    public UUID owner;
    public String ownerName = "";
    public final Set<BlockPos> scaffold = new LinkedHashSet<>();

    // --- live info (synced only) --------------------------------------------------------------------
    public final List<String> workerNames = new ArrayList<>();
    public int total = -1;
    public int done;
    public int phase = -1;
    public String note = "";
    public final List<ItemStack> missing = new ArrayList<>();

    // --- server only ----------------------------------------------------------------------------------
    private LinkedHashSet<BuildTask> tasks;
    private final Map<String, ItemStack> needs = new LinkedHashMap<>();
    /** foundation blocks still to fill: any filler (cobble, dirt, stone) will do, unlike blueprint cobblestone */
    private int fillerNeed;
    private final Map<UUID, Claim> claims = new LinkedHashMap<>();
    private final Map<BlockPos, Long> skipped = new HashMap<>();
    private boolean registered;
    private long lastScan;
    private long noteTime;
    private int syncHash;
    private Blueprint.Placement placement;
    private String placementKey;

    private static final class Claim {
        BuildTask task;
        long since;
        long time;
        String name;
    }

    // --- geometry -------------------------------------------------------------------------------------

    public EnumFacing facing() {
        if (world == null) return EnumFacing.NORTH;
        IBlockState s = world.getBlockState(pos);
        return s.getBlock() instanceof BlockBuildMarker ? s.getValue(BlockBuildMarker.FACING) : EnumFacing.NORTH;
    }

    public boolean isPath() {
        return BlueprintStore.PATH.equals(blueprintId);
    }

    /** Id actually built: the inserted blueprint wins over the list choice. */
    public String activeId() {
        String fromSchema = ItemBlueprint.blueprintId(schema);
        return fromSchema != null ? fromSchema : blueprintId;
    }

    public Blueprint blueprint() {
        if (world == null || isPathMode()) return null;
        return world.isRemote ? HelpfulVillagers.proxy.clientBlueprint(activeId()) : BlueprintStore.get(world, activeId());
    }

    public boolean isPathMode() {
        return ItemBlueprint.blueprintId(schema) == null && isPath();
    }

    /** Where the blueprint goes (null in path mode or while the blueprint is not known). */
    public Blueprint.Placement placement() {
        Blueprint bp = blueprint();
        if (bp == null) return null;
        String key = System.identityHashCode(bp) + "|" + facing() + turns + mirror + up + side;
        if (!key.equals(placementKey)) {
            placement = Blueprint.Placement.inFrontOf(bp, pos, facing(), turns, mirror, side, up);
            placementKey = key;
        }
        return placement;
    }

    /** Ground cells of the path, nearest first (columns; the Y is found in the world). */
    public List<BlockPos> pathColumns() {
        List<BlockPos> out = new ArrayList<>();
        EnumFacing f = facing(), right = f.rotateY();
        int w = MathHelper.clamp(pathWidth, 1, 3);
        for (int i = 1; i <= pathLength; i++) {
            for (int j = -(w - 1) / 2; j <= w / 2; j++) out.add(pos.offset(f, i).offset(right, j + side));
        }
        return out;
    }

    /** Surface block of a path column near the marker's height (null when there is none in reach). */
    public BlockPos pathSurface(BlockPos column) {
        for (int y = pos.getY() + 4 + up; y >= pos.getY() - 8 + up; y--) {
            BlockPos p = new BlockPos(column.getX(), y, column.getZ());
            IBlockState s = world.getBlockState(p);
            if (s.getMaterial().isLiquid()) return null;
            if (!s.getMaterial().blocksMovement() || s.getMaterial() == net.minecraft.block.material.Material.LEAVES
                    || s.getMaterial() == net.minecraft.block.material.Material.WOOD && !(s.getBlock() instanceof net.minecraft.block.BlockPlanks)) continue;
            return p;
        }
        return null;
    }

    public AxisAlignedBB siteBounds() {
        if (isPathMode()) {
            AxisAlignedBB bb = new AxisAlignedBB(pos);
            for (BlockPos c : pathColumns()) bb = bb.union(new AxisAlignedBB(c.getX(), pos.getY() - 8 + up, c.getZ(), c.getX() + 1, pos.getY() + 5 + up, c.getZ() + 1));
            return bb;
        }
        Blueprint.Placement p = placement();
        return p == null ? new AxisAlignedBB(pos) : p.bounds();
    }

    // --- settings from the GUI ------------------------------------------------------------------------

    public void applyField(int field, int value, String text, EntityPlayer player) {
        boolean geometry = false;
        switch (field) {
            case F_SELECT:
                if (started && !finished) break;
                if (text != null && (text.equals(BlueprintStore.PATH) || BlueprintStore.get(world, text) != null)) {
                    blueprintId = text;
                    geometry = true;
                    if (finished) finished = false;
                }
                break;
            case F_TURN: if (!started || finished) { turns = (turns + 1) & 3; geometry = true; } break;
            case F_MIRROR: if (!started || finished) { mirror = !mirror; geometry = true; } break;
            case F_UP: if (!started || finished) { up = MathHelper.clamp(value, -MAX_SHIFT, MAX_SHIFT); geometry = true; } break;
            case F_SIDE: if (!started || finished) { side = MathHelper.clamp(value, -MAX_SHIFT, MAX_SHIFT); geometry = true; } break;
            case F_LENGTH: if (!started || finished) { pathLength = MathHelper.clamp(value, 1, MAX_PATH); geometry = true; } break;
            case F_WIDTH: if (!started || finished) { pathWidth = MathHelper.clamp(value, 1, 3); geometry = true; } break;
            case F_BUILDERS: maxBuilders = MathHelper.clamp(value, 1, MAX_BUILDERS); break;
            case F_PROJECTION: projection = !projection; break;
            case F_FOUNDATION: foundation = !foundation; geometry = true; break;
            case F_PAUSE:
                paused = !paused;
                if (paused) claims.clear();
                break;
            case F_RESET:
                started = false;
                finished = false;
                paused = false;
                skipped.clear();
                claims.clear();
                geometry = true;
                break;
            case F_EJECT:
                if (!schema.isEmpty() && (!started || finished)) {
                    if (player != null && !player.inventory.addItemStackToInventory(schema.copy())) player.dropItem(schema.copy(), false);
                    else if (player == null) net.minecraft.block.Block.spawnAsEntity(world, pos, schema.copy());
                    schema = ItemStack.EMPTY;
                    geometry = true;
                }
                break;
            default: return;
        }
        if (geometry) {
            tasks = null;
            placementKey = null;
            if (finished && field != F_RESET) finished = false;
        }
        changed();
    }

    /** Puts a filled blueprint from the player's hand into the marker (the old one comes back). */
    public boolean insertSchema(EntityPlayer player, ItemStack held) {
        if (ItemBlueprint.blueprintId(held) == null) return false;
        if (started && !finished) return false;
        ItemStack old = schema;
        schema = held.copy();
        schema.setCount(1);
        if (!player.capabilities.isCreativeMode) held.shrink(1);
        if (!old.isEmpty() && !player.inventory.addItemStackToInventory(old)) player.dropItem(old, false);
        finished = false;
        tasks = null;
        placementKey = null;
        changed();
        return true;
    }

    // --- builders -------------------------------------------------------------------------------------

    public boolean accepts(EntityHelpfulVillager v) {
        if (finished || paused || world == null) return false;
        if (claims.containsKey(v.getUniqueID())) return true;
        return claims.size() < maxBuilders;
    }

    public boolean isWorker(EntityHelpfulVillager v) {
        return claims.containsKey(v.getUniqueID());
    }

    public void heartbeat(EntityHelpfulVillager v) {
        Claim c = claims.computeIfAbsent(v.getUniqueID(), k -> new Claim());
        c.name = v.getDisplayName().getUnformattedText();
        c.time = world.getTotalWorldTime();
    }

    public void release(EntityHelpfulVillager v) {
        claims.remove(v.getUniqueID());
    }

    public void dropTask(EntityHelpfulVillager v) {
        Claim c = claims.get(v.getUniqueID());
        if (c != null) c.task = null;
    }

    /** What the remaining work takes (items with counts). */
    public List<ItemStack> needs() {
        ensureTasks();
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack s : needs.values()) out.add(s.copy());
        return out;
    }

    /** Foundation blocks left (filled with whatever filler the builder carries). */
    public int fillerNeed() {
        ensureTasks();
        return fillerNeed;
    }

    /** Whether some open task of the current phase needs {@code item}-like stacks or none at all. */
    public int currentPhase() {
        ensureTasks();
        return phase;
    }

    public boolean hasTasks() {
        ensureTasks();
        return tasks != null && !tasks.isEmpty();
    }

    /** Open tasks of the current phase (copies; for the builder's planning). */
    public List<BuildTask> openTasks() {
        ensureTasks();
        List<BuildTask> out = new ArrayList<>();
        if (tasks == null) return out;
        for (BuildTask t : tasks) if (eligible(t)) out.add(t);
        return out;
    }

    private int minSolidY = Integer.MAX_VALUE;
    /** columns (x,z) with foundation still to fill: the top foundation y (walls above them wait) */
    private final Map<Long, Integer> holeTop = new HashMap<>();

    private static long columnKey(BlockPos p) {
        return ((long) p.getX() << 32) ^ (p.getZ() & 0xffffffffL);
    }
    /** wanted water/lava whose basin is closed all round (walls, floor): poured as soon as it is, not at the end */
    private final Set<BlockPos> sealed = new java.util.HashSet<>();
    /** liquids still to pour (farmland next to sealed water waits for it, it would dry out again) */
    private final List<BuildTask> openLiquids = new ArrayList<>();
    /** some liquid still waits for its basin: every finished block may close it, so look again soon */
    private boolean unsealed;
    /** phase-1 blocks other than tilling left at the last scan (walls and borders of a basin come first) */
    private int basinWork;

    private boolean eligible(BuildTask t) {
        Long until = skipped.get(t.pos);
        if (until != null && until >= world.getTotalWorldTime()) return false;
        if (t.type == BuildTask.Type.LIQUID) return liquidEligible(t);
        if (t.type.phase != phase) return false;
        if (phase == 1 && t.type != BuildTask.Type.PATH && t.pos.getY() > minSolidY + 1) return false;
        // over a hole still being filled: that column waits, the rest of the house goes on
        if (phase == 1 && t.type == BuildTask.Type.PLACE) {
            Integer f = holeTop.get(columnKey(t.pos));
            if (f != null && t.pos.getY() > f) return false;
        }
        return !(t.type == BuildTask.Type.PLACE && !t.needsItem() && t.state.getBlock() == Blocks.FARMLAND && waterPending(t.pos));
    }

    /** Liquids go in once their basin stands (wells, field channels), before the rest of the building. */
    private boolean liquidEligible(BuildTask t) {
        if (phase < 1) return false;
        if (phase >= 3) return true;
        if (!sealed.contains(t.pos)) return false;
        return phase != 1 || t.pos.getY() <= minSolidY + 1;
    }

    /** Water still to be poured within farmland range (4 blocks, same level or one up) of this cell. */
    private boolean waterPending(BlockPos p) {
        for (BuildTask w : openLiquids) {
            BlockPos q = w.pos;
            int dy = q.getY() - p.getY();
            if (dy < 0 || dy > 1 || Math.abs(q.getX() - p.getX()) > 4 || Math.abs(q.getZ() - p.getZ()) > 4) continue;
            if (w.state.getMaterial() != net.minecraft.block.material.Material.WATER) continue;
            Long until = skipped.get(q);
            if (until != null && until >= world.getTotalWorldTime()) continue;
            // the water goes in now, or once the channel's border stands: till afterwards
            if (liquidEligible(w) || phase <= 1 && basinWork > 0) return true;
        }
        return false;
    }

    /**
     * The next block for this builder: its own claim while still valid, otherwise the best open one it can do
     * ({@code canDo}: it carries the item, has the tool). Builders do not take blocks right next to each other.
     */
    public BuildTask nextTask(EntityHelpfulVillager v, Predicate<BuildTask> canDo) {
        ensureTasks();
        if (tasks == null || tasks.isEmpty()) return null;
        heartbeat(v);
        Claim mine = claims.get(v.getUniqueID());
        if (mine.task != null) {
            if (tasks.contains(mine.task) && eligible(mine.task) && valid(mine.task)) return mine.task;
            mine.task = null;
        }
        List<BlockPos> others = new ArrayList<>();
        for (Map.Entry<UUID, Claim> e : claims.entrySet()) {
            if (!e.getKey().equals(v.getUniqueID()) && e.getValue().task != null) others.add(e.getValue().task.pos);
        }
        double eyeX = v.posX, eyeY = v.posY + v.getEyeHeight(), eyeZ = v.posZ;
        BuildTask best = null;
        double bd = Double.MAX_VALUE;
        int checked = 0;
        for (BuildTask t : tasks) {
            if (!eligible(t) || !canDo.test(t)) continue;
            boolean clash = false;
            for (BlockPos o : others) {
                if (o.equals(t.pos) || o.distanceSq(t.pos) < 4) { clash = true; break; }
            }
            if (clash) continue;
            double dx = t.pos.getX() + 0.5 - eyeX, dy = t.pos.getY() + 0.5 - eyeY, dz = t.pos.getZ() + 0.5 - eyeZ;
            double d = dx * dx + dy * dy + dz * dz;
            double score = d;
            // within arm's reach right now (on a scaffold, in a well): those first
            if (d < 4.3 * 4.3) score -= 10_000;
            // top down when clearing, bottom up when building; water first (the farmland around it dries out
            // otherwise) and from the top (it runs down a shaft by itself)
            if (t.type == BuildTask.Type.DIG || t.type == BuildTask.Type.SCAFFOLD) score -= t.pos.getY() * 40;
            else if (t.type == BuildTask.Type.LIQUID) score -= t.pos.getY() * 40 + 3000;
            else score += t.pos.getY() * 40;
            if (score < bd) {
                if (!valid(t)) continue;
                bd = score;
                best = t;
            }
            if (++checked > 4000) break;
        }
        if (best != null) {
            mine.task = best;
            mine.since = world.getTotalWorldTime();
        }
        return best;
    }

    public void done(EntityHelpfulVillager v, BuildTask t) {
        if (tasks != null) tasks.remove(t);
        if (unsealed && t.type != BuildTask.Type.DIG) lastScan = 0;
        if (t.type == BuildTask.Type.SCAFFOLD) scaffold.remove(t.pos);
        Claim c = claims.get(v.getUniqueID());
        if (c != null && t.equals(c.task)) c.task = null;
        if (!started) {
            started = true;
            changed();
        }
        markDirty();
    }

    /** The block cannot be done now (out of reach, unsafe): left alone for two minutes. */
    public void skip(EntityHelpfulVillager v, BuildTask t) {
        skipped.put(t.pos, world.getTotalWorldTime() + 2400);
        Claim c = claims.get(v.getUniqueID());
        if (c != null && t.equals(c.task)) c.task = null;
    }

    public void addScaffold(BlockPos p) {
        scaffold.add(p.toImmutable());
        markDirty();
    }

    public void removeScaffold(BlockPos p) {
        if (scaffold.remove(p)) markDirty();
    }

    public boolean isScaffold(BlockPos p) {
        return scaffold.contains(p);
    }

    public void note(String key) {
        noteTime = world.getTotalWorldTime();
        if (!key.equals(note)) {
            note = key;
            changed();
        }
    }

    /** The builder could not get these (no stock, nothing to craft them from). */
    public void reportMissing(List<ItemStack> list) {
        List<ItemStack> n = new ArrayList<>();
        for (ItemStack s : list) if (n.size() < 12) n.add(s.copy());
        boolean same = n.size() == missing.size();
        for (int i = 0; same && i < n.size(); i++) {
            same = ItemStack.areItemStacksEqual(n.get(i), missing.get(i));
        }
        if (!same) {
            missing.clear();
            missing.addAll(n);
            changed();
        }
    }

    // --- what is wanted where -------------------------------------------------------------------------

    /** The wanted block at a world position (null outside the blueprint). */
    public IBlockState wantedAt(BlockPos p) {
        Blueprint.Placement pl = placement();
        if (pl == null || !pl.contains(p)) return null;
        return wantedMap().get(p);
    }

    private Map<BlockPos, IBlockState> wanted;
    private String wantedKey;

    public Map<BlockPos, IBlockState> wantedMap() {
        Blueprint.Placement pl = placement();
        if (pl == null) return java.util.Collections.emptyMap();
        if (wanted == null || !placementKey.equals(wantedKey)) {
            wanted = pl.worldBlocks();
            wantedKey = placementKey;
        }
        return wanted;
    }

    /** Whether a block in the world already is what the site wants there (builders never break those). */
    public boolean isFinishedBlock(BlockPos p) {
        IBlockState w = wantedAt(p);
        return w != null && !BlockItems.isAir(w) && BlockItems.matches(world.getBlockState(p), w);
    }

    /**
     * Whether the block at {@code w} counts as built. Like {@link BlockItems#matches}, except that the surface of
     * wanted water has to be real source blocks (a well or a field channel with only running water in it is not
     * done; under the surface running water is fine, it fills a shaft from the top).
     */
    public boolean built(BlockPos w, IBlockState cur, IBlockState want) {
        if (!BlockItems.matches(cur, want)) return false;
        if (BlockItems.phase(want) != BlockItems.Phase.LIQUID || !(want.getBlock() instanceof net.minecraft.block.BlockLiquid)) return true;
        IBlockState above = wantedMap().get(w.up());
        if (above != null && BlockItems.isLiquid(above)) return true;
        return BlockItems.isSource(cur, want.getMaterial());
    }

    // --- task list ------------------------------------------------------------------------------------

    private boolean areaLoaded() {
        AxisAlignedBB b = siteBounds();
        return world.isAreaLoaded(new BlockPos(b.minX - 1, 64, b.minZ - 1), new BlockPos(b.maxX + 1, 64, b.maxZ + 1));
    }

    private void ensureTasks() {
        if (finished || paused || world == null || world.isRemote) return;
        long now = world.getTotalWorldTime();
        if (tasks != null && now - lastScan < RESCAN && !tasks.isEmpty()) return;
        if (tasks != null && tasks.isEmpty() && now - lastScan < 20) return;
        scan();
    }

    /** Forces a fresh look at the world on the next request. */
    public void rescanSoon() {
        lastScan = 0;
    }

    private void scan() {
        lastScan = world.getTotalWorldTime();
        if (!areaLoaded()) {
            note("unloaded");
            tasks = null;
            return;
        }
        LinkedHashSet<BuildTask> out = new LinkedHashSet<>();
        needs.clear();
        fillerNeed = 0;
        int tot = 0, ok = 0;
        if (isPathMode()) {
            for (BlockPos c : pathColumns()) {
                BlockPos top = pathSurface(c);
                if (top == null) continue;
                tot++;
                IBlockState s = world.getBlockState(top);
                IBlockState above = world.getBlockState(top.up());
                boolean clear = BlockItems.isAir(above);
                if (!clear && !isSkipped(top.up()) && above.getBlockHardness(world, top.up()) >= 0 && !above.getMaterial().isLiquid()) {
                    out.add(new BuildTask(BuildTask.Type.DIG, top.up(), null, ItemStack.EMPTY));
                }
                if (s.getBlock() == Blocks.GRASS_PATH) { ok++; continue; }
                boolean soil = s.getBlock() == Blocks.GRASS || s.getBlock() == Blocks.DIRT
                        && s.getValue(net.minecraft.block.BlockDirt.VARIANT) != net.minecraft.block.BlockDirt.DirtType.PODZOL
                        || s.getBlock() == Blocks.MYCELIUM;
                if (!soil) { ok++; continue; }
                if (!isSkipped(top)) out.add(new BuildTask(BuildTask.Type.PATH, top, Blocks.GRASS_PATH.getDefaultState(), ItemStack.EMPTY));
            }
        } else {
            Blueprint.Placement pl = placement();
            if (pl == null) {
                note("no_blueprint");
                tasks = new LinkedHashSet<>();
                return;
            }
            int groundY = pl.groundY();
            for (Map.Entry<BlockPos, IBlockState> e : wantedMap().entrySet()) {
                BlockPos w = e.getKey();
                IBlockState want = e.getValue();
                if (scaffold.contains(w) || BlockItems.isUnbuildable(want)) continue;
                IBlockState cur = world.getBlockState(w);
                if (BlockItems.isFarmCrop(want)) {
                    // the builder makes the field, the farmer sows it: only grass and flowers in the way go
                    if (BlockItems.isSoftClutter(cur) && !isSkipped(w)) out.add(new BuildTask(BuildTask.Type.DIG, w, null, ItemStack.EMPTY));
                    continue;
                }
                boolean air = BlockItems.isAir(want);
                boolean companion = BlockItems.isCompanion(want);
                boolean counts = !air && !companion && BlockItems.phase(want) != BlockItems.Phase.NONE;
                if (counts) tot++;
                if (built(w, cur, want)) { if (counts) ok++; continue; }
                if (!air && w.getY() < groundY && BlockItems.acceptsGroundInstead(want) && BlockItems.isNaturalGround(cur)) { if (counts) ok++; continue; }
                if (isSkipped(w)) continue;
                boolean curAir = BlockItems.isAir(cur);
                boolean curLiquid = BlockItems.isLiquid(cur);
                if (!curAir && !curLiquid && !mayClear(w, cur)) continue;
                if (air || companion) {
                    if (!curAir && !curLiquid) out.add(new BuildTask(BuildTask.Type.DIG, w, null, ItemStack.EMPTY));
                    continue;
                }
                boolean convert = isConvertible(want, cur);
                if (!curAir && !curLiquid && !convert) {
                    out.add(new BuildTask(BuildTask.Type.DIG, w, null, ItemStack.EMPTY));
                    continue;
                }
                BlockItems.Phase ph = BlockItems.phase(want);
                BuildTask.Type type = ph == BlockItems.Phase.SOLID ? BuildTask.Type.PLACE
                        : ph == BlockItems.Phase.ATTACHED ? BuildTask.Type.ATTACH : ph == BlockItems.Phase.LIQUID ? BuildTask.Type.LIQUID : null;
                if (type == null) continue;
                ItemStack item = convert ? ItemStack.EMPTY : BlockItems.itemFor(world, w, want);
                if (!convert && item.isEmpty()) continue;
                out.add(new BuildTask(type, w, want, item));
                if (!item.isEmpty()) addNeed(item, type == BuildTask.Type.LIQUID ? 2 : Integer.MAX_VALUE);
            }
            if (foundation) scanFoundation(pl, out);
        }
        for (BlockPos s : scaffold) out.add(new BuildTask(BuildTask.Type.SCAFFOLD, s, null, ItemStack.EMPTY));
        tasks = out;
        findSealedLiquids(out);
        total = tot;
        done = ok;
        int ph = Integer.MAX_VALUE;
        long now = world.getTotalWorldTime();
        skipped.values().removeIf(t -> t < now);
        for (BuildTask t : out) {
            Long until = skipped.get(t.pos);
            if (until == null || until < now) ph = Math.min(ph, t.type.phase);
        }
        if (ph == Integer.MAX_VALUE && !out.isEmpty()) ph = 0;
        phase = ph == Integer.MAX_VALUE ? -1 : ph;
        minSolidY = Integer.MAX_VALUE;
        for (BuildTask t : out) {
            // foundation holes do not hold the whole building back (a deep dip nobody could fill stopped every
            // builder until the player filled it): only the columns above them wait
            if (t.type == BuildTask.Type.PLACE && !isSkipped(t.pos)) minSolidY = Math.min(minSolidY, t.pos.getY());
        }
        holeTop.clear();
        for (BuildTask t : out) {
            if (t.type != BuildTask.Type.FOUNDATION) continue;
            holeTop.merge(columnKey(t.pos), t.pos.getY(), Math::max);
        }
        if (note.equals("no_blueprint")) note = "";
        // blocks put off for later (out of reach, no water just now) are tried again before the site counts as done
        if (out.isEmpty() && skipped.isEmpty() && (started || tot > 0)) finish();
        else if (out.isEmpty() && !skipped.isEmpty() && onlyFoundationLeft()) finish();
        else if (out.isEmpty() && !skipped.isEmpty()) note("retry");
    }

    /**
     * Groups the liquids still to pour into bodies (connected wanted liquid) and keeps those whose every side but
     * the top already holds: a solid block, the same liquid or more of the body.
     */
    private void findSealedLiquids(Set<BuildTask> out) {
        sealed.clear();
        openLiquids.clear();
        Map<BlockPos, IBlockState> wm = wantedMap();
        Set<BlockPos> seen = new java.util.HashSet<>();
        for (BuildTask t : out) {
            if (t.type != BuildTask.Type.LIQUID) continue;
            openLiquids.add(t);
            if (seen.contains(t.pos)) continue;
            List<BlockPos> body = new ArrayList<>();
            java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
            queue.add(t.pos);
            seen.add(t.pos);
            boolean closed = true;
            while (!queue.isEmpty() && body.size() < 4096) {
                BlockPos p = queue.poll();
                body.add(p);
                // still earth where the water goes: dig it out first, it cannot be reached under water
                IBlockState here = world.getBlockState(p);
                if (here.getMaterial().blocksMovement() && !scaffold.contains(p)) closed = false;
                for (EnumFacing f : EnumFacing.values()) {
                    BlockPos n = p.offset(f);
                    IBlockState wn = wm.get(n);
                    if (wn != null && BlockItems.isLiquid(wn) && wn.getMaterial() == t.state.getMaterial()) {
                        if (seen.add(n)) queue.add(n);
                        continue;
                    }
                    if (f == EnumFacing.UP) continue;
                    IBlockState s = world.getBlockState(n);
                    if (!s.getMaterial().blocksMovement() && !(BlockItems.isLiquid(s) && s.getMaterial() == t.state.getMaterial())) closed = false;
                }
            }
            if (closed) sealed.addAll(body);
        }
        unsealed = false;
        basinWork = 0;
        for (BuildTask t : out) {
            if (t.type == BuildTask.Type.LIQUID && !sealed.contains(t.pos)) unsealed = true;
            boolean tilling = t.type == BuildTask.Type.PLACE && !t.needsItem() && t.state.getBlock() == Blocks.FARMLAND;
            if (t.type.phase == 1 && !tilling && !isSkipped(t.pos)) basinWork++;
        }
    }

    private boolean coveredHole(BlockPos p, int floorY) {
        BlockPos top = new BlockPos(p.getX(), floorY, p.getZ());
        IBlockState s = world.getBlockState(top);
        return s.getMaterial().blocksMovement() && !s.getBlock().isReplaceable(world, top);
    }

    private void scanFoundation(Blueprint.Placement pl, Set<BuildTask> out) {
        Blueprint bp = pl.blueprint;
        for (Blueprint.Entry e : bp.blocks) {
            if (e.pos.getY() != 0) continue;
            IBlockState want = pl.stateFor(e.state);
            if (BlockItems.phase(want) != BlockItems.Phase.SOLID || !want.isFullCube()) continue;
            BlockPos w = pl.toWorld(e.pos);
            // the floor block already stands over this column: a hole under it can no longer be reached and
            // holds nothing up - it kept the site in phase 1 for ever (doors and torches never went in)
            if (coveredHole(w, w.getY())) continue;
            for (int d = 1; d <= 8; d++) {
                BlockPos p = w.down(d);
                IBlockState s = world.getBlockState(p);
                if (s.getMaterial().blocksMovement() && !s.getBlock().isReplaceable(world, p)) break;
                if (scaffold.contains(p) || isSkipped(p)) continue;
                if (!BlockItems.isAir(s) && !BlockItems.isLiquid(s)) {
                    if (mayClear(p, s)) out.add(new BuildTask(BuildTask.Type.DIG, p, null, ItemStack.EMPTY));
                    continue;
                }
                out.add(new BuildTask(BuildTask.Type.FOUNDATION, p, Blocks.COBBLESTONE.getDefaultState(), new ItemStack(Blocks.COBBLESTONE)));
                fillerNeed++;
            }
        }
    }

    /**
     * Everything is built and only foundation blocks were put off: cells under the finished building that
     * nobody can get to (a dip under a wall corner). The house stands without them - retrying them for ever
     * kept the builder walking round the corner.
     */
    private boolean onlyFoundationLeft() {
        Blueprint.Placement pl = isPathMode() ? null : placement();
        if (pl == null) return false;
        for (BlockPos p : skipped.keySet()) if (pl.contains(p)) return false;
        return true;
    }

    /** Things never broken for a building: unbreakable blocks, other markers, containers and machines. */
    private boolean mayClear(BlockPos p, IBlockState s) {
        if (s.getBlockHardness(world, p) < 0) return false;
        if (s.getBlock() instanceof BlockBuildMarker || s.getBlock() instanceof BlockQuarryMarker) return false;
        // nor the block a marker stands on (it pops off, and the site with it)
        net.minecraft.block.Block up = world.getBlockState(p.up()).getBlock();
        if (up instanceof BlockBuildMarker || up instanceof BlockQuarryMarker) return false;
        return !s.getBlock().hasTileEntity(s) || s.getBlock() == Blocks.BED || s.getBlock() instanceof net.minecraft.block.BlockSign
                || s.getBlock() instanceof net.minecraft.block.BlockFlowerPot;
    }

    /** Grass, farmland and paths are made from the dirt that is there (hoe, shovel), not by digging it out. */
    public static boolean isConvertible(IBlockState want, IBlockState cur) {
        net.minecraft.block.Block w = want.getBlock(), c = cur.getBlock();
        boolean soil = c == Blocks.DIRT && cur.getValue(net.minecraft.block.BlockDirt.VARIANT) == net.minecraft.block.BlockDirt.DirtType.DIRT
                || c == Blocks.GRASS || c == Blocks.FARMLAND || c == Blocks.GRASS_PATH;
        return soil && (w == Blocks.FARMLAND || w == Blocks.GRASS_PATH || w == Blocks.GRASS);
    }

    private void addNeed(ItemStack item, int cap) {
        String k = RecipeIndex.key(item);
        ItemStack have = needs.get(k);
        if (have == null) {
            ItemStack c = item.copy();
            needs.put(k, c);
        } else if (have.getCount() < cap && have.getCount() + item.getCount() <= 4096) {
            have.grow(item.getCount());
        }
    }

    private boolean isSkipped(BlockPos p) {
        Long until = skipped.get(p);
        return until != null && until >= world.getTotalWorldTime();
    }

    public boolean valid(BuildTask t) {
        if (!world.isBlockLoaded(t.pos)) return false;
        IBlockState s = world.getBlockState(t.pos);
        switch (t.type) {
            case DIG:
                return !BlockItems.isAir(s) && !BlockItems.isLiquid(s) && mayClear(t.pos, s) && !isFinishedBlock(t.pos);
            case SCAFFOLD:
                return scaffold.contains(t.pos);
            case PATH:
                return (s.getBlock() == Blocks.GRASS || s.getBlock() == Blocks.DIRT || s.getBlock() == Blocks.MYCELIUM)
                        && BlockItems.isAir(world.getBlockState(t.pos.up()));
            case FOUNDATION:
                return BlockItems.isAir(s) || BlockItems.isLiquid(s) || s.getBlock().isReplaceable(world, t.pos);
            case PLACE:
                if (isConvertible(t.state, s)) {
                    if (BlockItems.matches(s, t.state)) return false;
                    // a hoe or a shovel only works with nothing on top
                    IBlockState above = world.getBlockState(t.pos.up());
                    return t.state.getBlock() == Blocks.GRASS || BlockItems.isAir(above) || BlockItems.isFarmCrop(above);
                }
                if (!(BlockItems.isAir(s) || BlockItems.isLiquid(s) || s.getBlock().isReplaceable(world, t.pos))) return false;
                return !BlockItems.falls(t.state) || !BlockItems.isAir(world.getBlockState(t.pos.down()));
            case ATTACH:
                if (!(BlockItems.isAir(s) || s.getBlock().isReplaceable(world, t.pos))) return false;
                return supportOk(t);
            case LIQUID:
                return !built(t.pos, s, t.state) && (BlockItems.isAir(s) || BlockItems.isLiquid(s) || s.getBlock().isReplaceable(world, t.pos));
            default:
                return false;
        }
    }

    /** Torches need a wall, crops farmland, doors a floor... checked like a player placing them. */
    private boolean supportOk(BuildTask t) {
        try {
            net.minecraft.block.Block b = t.state.getBlock();
            if (b instanceof net.minecraft.block.BlockTorch) {
                EnumFacing f = t.state.getValue(net.minecraft.block.BlockTorch.FACING);
                BlockPos on = t.pos.offset(f.getOpposite());
                return world.getBlockState(on).getBlockFaceShape(world, on, f) == net.minecraft.block.state.BlockFaceShape.SOLID
                        || f == EnumFacing.UP && world.getBlockState(on).getBlock().canPlaceTorchOnTop(world.getBlockState(on), world, on);
            }
            if (b instanceof net.minecraft.block.BlockLadder) {
                EnumFacing f = t.state.getValue(net.minecraft.block.BlockLadder.FACING);
                BlockPos on = t.pos.offset(f.getOpposite());
                return world.getBlockState(on).getBlockFaceShape(world, on, f) == net.minecraft.block.state.BlockFaceShape.SOLID;
            }
            if (b instanceof net.minecraft.block.BlockBed) {
                return BlockItems.isAir(world.getBlockState(t.pos.offset(t.state.getValue(net.minecraft.block.BlockBed.FACING))))
                        || world.getBlockState(t.pos.offset(t.state.getValue(net.minecraft.block.BlockBed.FACING))).getBlock().isReplaceable(world, t.pos);
            }
            return b.canPlaceBlockAt(world, t.pos);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private void finish() {
        if (finished) return;
        finished = true;
        tasks = null;
        claims.clear();
        missing.clear();
        changed();
        if (owner != null) {
            EntityPlayer p = world.getPlayerEntityByUUID(owner);
            if (p != null) p.sendMessage(new TextComponentTranslation("msg.helpfulvillagers.build_done", pos.getX(), pos.getY(), pos.getZ()));
        }
    }

    // --- ticking --------------------------------------------------------------------------------------

    @Override
    public void update() {
        if (world.isRemote) return;
        if (!registered) {
            registered = true;
            BuildSites.add(world, pos);
        }
        long now = world.getTotalWorldTime();
        if (now % 20 == 0) {
            claims.values().removeIf(c -> now - c.time > CLAIM_TIMEOUT);
            if (!note.isEmpty() && now - noteTime > 1200) note = "";
            workerNames.clear();
            for (Claim c : claims.values()) workerNames.add(c.name == null ? "?" : c.name);
            // the GUI shows progress even with nobody working
            if (!finished && !paused && (tasks == null || now - lastScan > (claims.isEmpty() ? 200 : RESCAN))) scan();
            int h = syncKey();
            if (h != syncHash) {
                syncHash = h;
                sync();
            }
        }
    }

    private int syncKey() {
        return java.util.Objects.hash(workerNames, done, total, phase, note, started, finished, paused, scaffold.size(), missing.size());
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

    @Override
    public void onLoad() {
        if (world != null && !world.isRemote) BuildSites.add(world, pos);
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (world != null) {
            BuildSites.remove(world, pos);
            if (world.isRemote) HelpfulVillagers.proxy.disposeProjection(this);
        }
    }

    @Override
    public void onChunkUnload() {
        if (world != null) {
            BuildSites.remove(world, pos);
            if (world.isRemote) HelpfulVillagers.proxy.disposeProjection(this);
        }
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
        return 192 * 192;
    }

    // --- NBT ------------------------------------------------------------------------------------------

    private void writeSettings(NBTTagCompound t) {
        t.setString("Blueprint", blueprintId);
        if (!schema.isEmpty()) t.setTag("Schema", schema.writeToNBT(new NBTTagCompound()));
        t.setInteger("Turns", turns);
        t.setBoolean("Mirror", mirror);
        t.setInteger("Up", up);
        t.setInteger("Side", side);
        t.setInteger("PathLength", pathLength);
        t.setInteger("PathWidth", pathWidth);
        t.setInteger("MaxBuilders", maxBuilders);
        t.setBoolean("Projection", projection);
        t.setBoolean("Paused", paused);
        t.setBoolean("Foundation", foundation);
        t.setBoolean("Started", started);
        t.setBoolean("Finished", finished);
        t.setString("OwnerName", ownerName == null ? "" : ownerName);
        NBTTagList sc = new NBTTagList();
        for (BlockPos p : scaffold) sc.appendTag(new net.minecraft.nbt.NBTTagLong(p.toLong()));
        t.setTag("Scaffold", sc);
    }

    private void readSettings(NBTTagCompound t) {
        blueprintId = t.hasKey("Blueprint") ? t.getString("Blueprint") : "hv:small_house";
        schema = t.hasKey("Schema") ? new ItemStack(t.getCompoundTag("Schema")) : ItemStack.EMPTY;
        turns = t.getInteger("Turns") & 3;
        mirror = t.getBoolean("Mirror");
        up = t.getInteger("Up");
        side = t.getInteger("Side");
        pathLength = t.hasKey("PathLength") ? t.getInteger("PathLength") : 16;
        pathWidth = t.hasKey("PathWidth") ? t.getInteger("PathWidth") : 3;
        maxBuilders = t.hasKey("MaxBuilders") ? t.getInteger("MaxBuilders") : MAX_BUILDERS;
        projection = !t.hasKey("Projection") || t.getBoolean("Projection");
        paused = t.getBoolean("Paused");
        foundation = !t.hasKey("Foundation") || t.getBoolean("Foundation");
        started = t.getBoolean("Started");
        finished = t.getBoolean("Finished");
        ownerName = t.getString("OwnerName");
        scaffold.clear();
        NBTTagList sc = t.getTagList("Scaffold", Constants.NBT.TAG_LONG);
        for (int i = 0; i < sc.tagCount(); i++) scaffold.add(BlockPos.fromLong(((net.minecraft.nbt.NBTTagLong) sc.get(i)).getLong()));
        placementKey = null;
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
        t.setInteger("Total", total);
        t.setInteger("Done", done);
        t.setInteger("Phase", phase);
        t.setString("Note", note);
        NBTTagList m = new NBTTagList();
        for (ItemStack s : missing) {
            NBTTagCompound c = s.writeToNBT(new NBTTagCompound());
            c.setInteger("Big", s.getCount());
            m.appendTag(c);
        }
        t.setTag("Missing", m);
        return t;
    }

    @Override
    public void handleUpdateTag(NBTTagCompound t) {
        super.readFromNBT(t);
        readSync(t);
    }

    /** Bumped on every sync: the projection rebuilds when it changes. */
    public int clientVersion;

    private void readSync(NBTTagCompound t) {
        readSettings(t);
        workerNames.clear();
        NBTTagList w = t.getTagList("Workers", Constants.NBT.TAG_STRING);
        for (int i = 0; i < w.tagCount(); i++) workerNames.add(w.getStringTagAt(i));
        total = t.getInteger("Total");
        done = t.getInteger("Done");
        phase = t.getInteger("Phase");
        note = t.getString("Note");
        missing.clear();
        NBTTagList m = t.getTagList("Missing", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < m.tagCount(); i++) {
            ItemStack s = new ItemStack(m.getCompoundTagAt(i));
            if (s.isEmpty()) continue;
            s.setCount(m.getCompoundTagAt(i).getInteger("Big"));
            missing.add(s);
        }
        clientVersion++;
    }

    @Override
    public SPacketUpdateTileEntity getUpdatePacket() {
        return new SPacketUpdateTileEntity(pos, 0, getUpdateTag());
    }

    @Override
    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
        readSync(pkt.getNbtCompound());
    }

    /** Client-side projection cache (owned by the renderer). */
    public transient Object projectionState;

    /** One line for /hvdebug. */
    public String debug() {
        StringBuilder sb = new StringBuilder("build ").append(pos).append(' ').append(facing()).append(' ').append(activeId());
        Blueprint.Placement p = isPathMode() ? null : placement();
        if (p != null) sb.append(" at ").append(p.min).append(" size ").append(p.size).append(" rot=").append(p.rotation);
        sb.append(" filler=").append(fillerNeed).append(" phase=").append(phase).append(" done=").append(done).append('/').append(total)
                .append(" tasks=").append(tasks == null ? "-" : tasks.size()).append(" workers=").append(claims.size())
                .append(" scaffold=").append(scaffold.size()).append(" skipped=").append(skipped.size());
        if (started) sb.append(" started");
        if (finished) sb.append(" finished");
        if (paused) sb.append(" paused");
        if (!note.isEmpty()) sb.append(" note=").append(note);
        if (!needs.isEmpty()) {
            sb.append(" needs=");
            int n = 0;
            for (ItemStack s : needs.values()) {
                if (n++ > 8) break;
                sb.append(s.getItem().getRegistryName().getPath()).append('@').append(s.getMetadata()).append('x').append(s.getCount()).append(',');
            }
        }
        if (tasks != null && !tasks.isEmpty()) {
            sb.append(" open=");
            int n = 0;
            for (BuildTask t : tasks) {
                if (n++ >= 8) break;
                sb.append(t.type).append('@').append(t.pos.getX()).append(',').append(t.pos.getY()).append(',').append(t.pos.getZ())
                        .append(':').append(t.state.getBlock().getRegistryName().getPath()).append(eligible(t) ? "+" : "-")
                        .append(valid(t) ? "" : "!inv").append(skipped.containsKey(t.pos) ? "(skip)" : "").append(' ');
            }
            sb.append("minSolidY=").append(minSolidY);
        }
        if (!missing.isEmpty()) {
            sb.append(" missing=");
            for (ItemStack s : missing) sb.append(s.getItem().getRegistryName().getPath()).append('x').append(s.getCount()).append(',');
        }
        return sb.toString();
    }
}
