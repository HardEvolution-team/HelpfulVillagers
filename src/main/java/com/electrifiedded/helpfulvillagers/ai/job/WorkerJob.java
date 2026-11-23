package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.helpfulvillagers.ai.CraftTask;
import com.electrifiedded.helpfulvillagers.craft.CraftOrder;
import com.electrifiedded.helpfulvillagers.craft.RecipeIndex;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.VillagerInventory;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.InventoryUtil;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import com.electrifiedded.archaiclib.storage.StorageAccess;
import com.electrifiedded.archaiclib.storage.StorageAnimator;
import net.minecraftforge.items.IItemHandler;
import net.minecraft.item.Item;
import net.minecraft.item.ItemArmor;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Common day of a working villager: take player craft orders first, make sure a tool is in hand,
 * gather during the day, carry the haul to the guild hall chests when full or at nightfall, and spend
 * the night in the hall working on the village craft queue.
 */
public abstract class WorkerJob extends Job {

    protected boolean storeRequested;
    private int craftCheck;
    private int toolCheck;
    private BlockPos fetchChest;
    private BlockPos restSpot;
    private int restTicks;
    private BlockPos gearChest;
    private int gearSlot;
    private long nextGearScan;

    protected WorkerJob(EntityHelpfulVillager v) {
        super(v);
    }

    @Override
    public boolean shouldRun() {
        return v.village() != null && v.hall() != null && !v.isChild();
    }

    /** Whether this job gathers right now (default: daytime). */
    protected boolean worksNow() {
        return world.isDaytime() || v.worksAtNight();
    }

    /** Called while the villager has to walk off for a craft order (miner: get out of the pit). True once away. */
    protected boolean leaveWorksite() {
        return true;
    }

    /** One tick of actual gathering. */
    protected abstract void work();

    /** No chest takes anything and the bag is full: drop worthless stuff so work can go on. True if room was made. */
    protected boolean discardJunkWhenFull() {
        return false;
    }

    /** How many of this stack the villager keeps when emptying its bag (seeds, saplings, floor blocks...). */
    protected int keep(ItemStack stack) {
        return 0;
    }

    @Override
    public void tick() {
        if (v.craftTask != null) {
            status = "craft";
            if (!leaveWorksite()) {
                status = "craft: leaving worksite";
                return;
            }
            if (!v.craftTask.tick()) v.craftTask = null;
            return;
        }
        if (--craftCheck <= 0) {
            craftCheck = 20;
            CraftTask t = CraftTask.tryStart(v, !worksNow());
            if (t != null) {
                pause();
                v.craftTask = t;
                return;
            }
        }
        if (!worksNow() && homeward()) return;
        if (profession().isGatherer() && gathererGear()) return;
        if (!profession().isGatherer() && profession().needsTool() && !v.hasTool() && !v.equipToolFromInventory()) {
            status = "fetchTool";
            fetchTool();
            return;
        }
        if (!worksNow() || storeRequested || v.inventory.isMainFull()) {
            status = "store";
            storeAndRest();
            return;
        }
        // two minutes on one spot without getting anything done: drop the goal and look for another
        if (giveUpPending || stalled(2400)) {
            giveUpPending = false;
            onStall();
            return;
        }
        work();
    }

    // --- storing --------------------------------------------------------------------------------------

    /** What the bag holds beyond the amounts the job keeps (one copy per bag stack, with the excess count). */
    protected java.util.List<ItemStack> storable() {
        java.util.List<ItemStack> out = new java.util.ArrayList<>();
        Map<String, Integer> kept = new HashMap<>();
        for (int i = 0; i < VillagerInventory.MAIN; i++) {
            ItemStack s = v.inventory.getStackInSlot(i);
            if (s.isEmpty()) continue;
            String k = RecipeIndex.key(s);
            int allowed = Math.max(0, keep(s) - kept.getOrDefault(k, 0));
            int keepHere = Math.min(allowed, s.getCount());
            kept.merge(k, keepHere, Integer::sum);
            if (s.getCount() > keepHere) {
                ItemStack c = s.copy();
                c.setCount(s.getCount() - keepHere);
                out.add(c);
            }
        }
        return out;
    }

    protected boolean hasSomethingToStore() {
        return !storable().isEmpty();
    }

    private BlockPos storeChest;

    /**
     * Far from the hall: one fixed goal, the hall entrance, until close. Chests and rest spots change every
     * few seconds and each change restarted the path search, which from 80+ blocks never finished: the
     * villager stood out there all night. True while still on the way.
     */
    protected boolean homeward() {
        GuildHall hall = v.hall();
        if (hall == null || hall.entrance == null) return false;
        if (v.getDistanceSqToCenter(hall.entrance) < 24 * 24 || hall.contains(v.posX, v.posY, v.posZ)) return false;
        if (!leaveWorksite()) { status = "home: leaving worksite"; return true; }
        status = "home -> " + hall.entrance + " " + moveDebug();
        if (!goTo(hall.entrance, 3.0) && stuckFor(600)) clearMove(); // plan again from wherever it got to
        return true;
    }

    protected void storeAndRest() {
        GuildHall hall = v.hall();
        if (hall == null) return;
        if (homeward()) return;
        java.util.List<ItemStack> toStore = storable();
        if (!toStore.isEmpty()) {
            VillageRecord village = v.village();
            // own hall first; full or no chests there: any hall chest of the village that still takes something
            if (storeChest == null || v.ticksExisted % 40 == 0) {
                storeChest = village != null ? village.chestAccepting(world, toStore, hall, v.getPosition()) : null;
                if (storeChest != null && isUnreachable(storeChest)) storeChest = null;
            }
            if (storeChest != null) {
                status = "store -> " + storeChest + " " + moveDebug();
                if (goTo(storeChest, 2.5)) {
                    // empty into this chest and every chest right next to it (double chests, chest walls)
                    java.util.List<BlockPos> targets = village.chestsNear(storeChest, 3.0);
                    if (!targets.contains(storeChest)) targets.add(0, storeChest);
                    for (BlockPos c : targets) {
                        dumpInto(c);
                        if (!hasSomethingToStore()) break;
                    }
                    v.swing();
                    storeChest = null;
                    // still carrying stuff and some chest takes it: keep going even in daytime
                    storeRequested = hasSomethingToStore() && village.chestAccepting(world, storable(), hall) != null;
                }
                return;
            }
        }
        storeRequested = false;
        storeChest = null;
        if (!toStore.isEmpty() && v.inventory.isMainFull() && worksNow() && discardJunkWhenFull()) return;
        rest(hall);
    }

    protected void rest(GuildHall hall) {
        if (hall == v.hall() && homeward()) return;
        if (restSpot == null || --restTicks <= 0 || !hall.inside.contains(restSpot)) {
            restSpot = pickRestSpot(hall);
            restTicks = 300 + v.getRNG().nextInt(300);
        }
        // already standing somewhere in the hall: stay put instead of pushing toward a far corner
        if (hall.contains(v.posX, v.posY, v.posZ) && v.getNavigator().noPath() && restTicks % 100 != 0
                && v.isNear(restSpot, 4.0) && v.getDistanceSqToCenter(hall.door) > 4.0) { // never park in the doorway
            return;
        }
        if (goTo(restSpot, 1.5)) return;
        if (isStuck()) {
            restSpot = pickRestSpot(hall);
            clearMove();
        }
    }

    private BlockPos pickRestSpot(GuildHall hall) {
        for (int i = 0; i < 8; i++) {
            BlockPos p = hall.randomInside(v.getRNG());
            if (!isUnreachable(p) && v.canStandAt(p)) return p;
        }
        return hall.randomInside(v.getRNG());
    }

    private void dumpInto(BlockPos chestPos) {
        IItemHandler chest = StorageAccess.handler(world, chestPos);
        if (chest == null) return;
        boolean moved = false;
        Map<String, Integer> kept = new HashMap<>();
        for (int i = 0; i < VillagerInventory.MAIN; i++) {
            ItemStack s = v.inventory.getStackInSlot(i);
            if (s.isEmpty()) continue;
            String k = RecipeIndex.key(s);
            int allowed = Math.max(0, keep(s) - kept.getOrDefault(k, 0));
            int keepHere = Math.min(allowed, s.getCount());
            kept.merge(k, keepHere, Integer::sum);
            if (keepHere >= s.getCount()) continue;
            ItemStack give = s.copy();
            give.setCount(s.getCount() - keepHere);
            ItemStack rest = StorageAccess.insert(chest, give, false);
            if (rest.getCount() != give.getCount()) moved = true;
            ItemStack left = s.copy();
            left.setCount(keepHere + rest.getCount());
            v.inventory.setInventorySlotContents(i, left.getCount() > 0 ? left : ItemStack.EMPTY);
        }
        if (moved) StorageAnimator.open(world, chestPos, 20);
        v.inventory.markDirty();
    }

    // --- exploring ------------------------------------------------------------------------------------

    /** A random surface spot {@code beyond} blocks outside the village edge. */
    protected BlockPos exploreTarget(int beyond) {
        VillageRecord village = v.village();
        BlockPos c = village != null ? village.center : v.getPosition();
        int r = (village != null ? village.radius : 16) + beyond;
        double a = v.getRNG().nextDouble() * Math.PI * 2;
        int x = c.getX() + (int) Math.round(Math.cos(a) * r);
        int z = c.getZ() + (int) Math.round(Math.sin(a) * r);
        return world.getHeight(new BlockPos(x, 0, z));
    }

    protected boolean insideAnyHall(BlockPos p) {
        VillageRecord village = v.village();
        if (village == null) return false;
        for (GuildHall h : village.halls()) if (h.contains(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5)) return true;
        return false;
    }

    // --- tools ----------------------------------------------------------------------------------------

    private boolean gathererGear() {
        boolean missing = !v.hasTool() && !v.equipToolFromInventory();
        long now = world.getTotalWorldTime();
        if (!missing && v.ticksExisted % 100 == 0) cancelToolOrders(v.village());
        if (gearChest == null && now >= nextGearScan) {
            nextGearScan = now + (missing ? 40 : 400);
            double best = 0;
            for (BlockPos pos : v.village().storagePositions(v.hall())) {
                if (isUnreachable(pos)) continue;
                IItemHandler h = StorageAccess.handler(world, pos);
                if (h == null) continue;
                for (int i = 0; i < h.getSlots(); i++) {
                    double gain = gearGain(h.getStackInSlot(i), missing);
                    if (gain > best && !h.extractItem(i, 1, true).isEmpty()) {
                        best = gain;
                        gearChest = pos;
                        gearSlot = i;
                    }
                }
            }
            if (gearChest == null && missing && !villageHasTool()) orderTool(v.village());
        }
        if (gearChest == null) {
            if (missing) status = "no tool (chests " + toolsSeen + " for " + toolsLacking + ")";
            if (missing && leaveWorksite()) rest(v.hall());
            return missing;
        }
        status = "equipment -> " + gearChest;
        if (!leaveWorksite()) return true;
        if (!goTo(gearChest, 2.5)) {
            if (isStuck()) { markUnreachable(gearChest, 600); gearChest = null; nextGearScan = now + 1; }
            return true;
        }
        IItemHandler h = StorageAccess.handler(world, gearChest);
        if (h != null && gearSlot < h.getSlots() && gearGain(h.getStackInSlot(gearSlot), missing) > 0) {
            ItemStack got = h.extractItem(gearSlot, 1, false);
            if (!got.isEmpty()) {
                if (!profession().isTool(got) && profession().isSecondaryTool(got)) {
                    v.inventory.addOrDrop(got); // keep the pickaxe in hand until digging soil
                } else {
                    EntityEquipmentSlot slot = got.getItem() instanceof ItemArmor ? ((ItemArmor)got.getItem()).armorType : EntityEquipmentSlot.MAINHAND;
                    ItemStack old = v.getItemStackFromSlot(slot);
                    v.setItemStackToSlot(slot, got);
                    if (!old.isEmpty()) v.inventory.addOrDrop(old);
                }
                StorageAnimator.open(world, gearChest, 20);
                v.swing();
            }
        }
        gearChest = null;
        nextGearScan = now + 1;
        return true;
    }

    private double gearGain(ItemStack s, boolean missing) {
        if (profession().isTool(s)) {
            double owned = profession().toolQuality(v.getHeldItemMainhand());
            for (int i = 0; i < VillagerInventory.MAIN; i++) {
                owned = Math.max(owned, profession().toolQuality(v.inventory.getStackInSlot(i)));
            }
            return profession().toolQuality(s) - owned;
        }
        if (!missing && profession().isSecondaryTool(s) && !v.inventory.isMainFull()
                && !profession().isSecondaryTool(v.getHeldItemMainhand()) && v.inventory.find(profession()::isSecondaryTool) < 0) {
            return 10 + s.getDestroySpeed(net.minecraft.init.Blocks.DIRT.getDefaultState());
        }
        if (!missing && s.getItem() instanceof ItemArmor) {
            ItemArmor piece = (ItemArmor)s.getItem();
            if (v.getItemStackFromSlot(piece.armorType).isEmpty()) return 1 + piece.damageReduceAmount;
        }
        return 0;
    }

    protected void fetchTool() {
        fetchSupply(profession()::isTool, 1, true);
    }

    /**
     * Gets an item from the village chests. When none is stored and {@code orderIfMissing}, the cheapest
     * tool of the job is put on the village craft queue.
     */
    protected boolean fetchSupply(Predicate<ItemStack> what, int amount, boolean orderIfMissing) {
        VillageRecord village = v.village();
        GuildHall hall = v.hall();
        if (village == null || hall == null) return false;
        if (fetchChest == null || --toolCheck <= 0) {
            toolCheck = 40;
            fetchChest = village.findInChests(world, what, hall, v.getPosition(), p -> !isUnreachable(p));
            if (fetchChest == null && orderIfMissing && !villageHasTool()) orderTool(village);
        }
        if (fetchChest == null) {
            rest(hall);
            return false;
        }
        if (!goTo(fetchChest, 2.5)) {
            if (isStuck()) {
                markUnreachable(fetchChest, 600);
                fetchChest = null;
            }
            return false;
        }
        IItemHandler storage = StorageAccess.handler(world, fetchChest);
        BlockPos from = fetchChest;
        fetchChest = null;
        if (storage != null) {
            ItemStack got = StorageAccess.extract(storage, what, amount);
            if (!got.isEmpty()) {
                StorageAnimator.open(world, from, 20);
                v.swing();
                v.inventory.addOrDrop(got);
                v.equipToolFromInventory();
                return true;
            }
        }
        return false;
    }

    /**
     * Any tool of the job lying in a village storage, reachable or not: a chest that is only out of reach for
     * a moment (door shut, a villager in the way) must not make the crafter forge a new, often worse, tool.
     */
    private boolean villageHasTool() {
        VillageRecord village = v.village();
        if (village == null) return false;
        int tools = 0;
        for (BlockPos pos : village.storagePositions(null)) {
            if (isUnreachable(pos)) continue; // a chest nobody gets to must not keep the order back for good
            IItemHandler h = StorageAccess.handler(world, pos);
            if (h == null) continue;
            for (int i = 0; i < h.getSlots(); i++) if (profession().isTool(h.getStackInSlot(i))) tools += h.getStackInSlot(i).getCount();
        }
        // one pickaxe in the chest is no reason for three new miners to wait: it only covers one of them
        int lacking = lackingTool(village);
        toolsSeen = tools; toolsLacking = lacking;
        if (tools == 0) return false;
        return tools >= lacking;
    }
    private int toolsSeen, toolsLacking;

    /** Villagers of this job in the village with no tool in hand or bag. */
    private int lackingTool(VillageRecord village) {
        int lacking = 0;
        for (com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager o : world.getEntitiesWithinAABB(
                com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager.class, village.bounds().grow(64, 32, 64))) {
            if (o.isEntityAlive() && !o.isChild() && o.village() == village && o.getJob() == profession()
                    && !o.hasTool() && o.inventory.find(profession()::isTool) < 0) lacking++;
        }
        return lacking;
    }

    /**
     * Waiting tool orders of this job are dropped once nobody of the job lacks a tool any more (orders carry
     * the job's display name only, which all villagers of a job share: never cancel by name alone).
     */
    private void cancelToolOrders(VillageRecord village) {
        if (village == null || lackingTool(village) > 0) return;
        village.queue.removeIf(o -> !o.byPlayer() && o.forProfession == profession() && profession().isTool(o.item));
    }

    private void orderTool(VillageRecord village) {
        for (CraftOrder o : village.active) {
            if (!o.byPlayer() && o.forProfession == profession()) return;
        }
        CraftOrder existing = null;
        for (CraftOrder o : village.queue) {
            if (!o.byPlayer() && o.forProfession == profession() && profession().isTool(o.item)) existing = o;
        }
        // Best tool the village can make from its stock; request a starter if nothing is feasible yet.
        java.util.List<net.minecraft.item.Item> byPrice = new java.util.ArrayList<>(profession().tools);
        byPrice.sort(java.util.Comparator.comparingDouble((Item t) -> profession().toolQuality(new ItemStack(t))).reversed());
        if (byPrice.isEmpty()) return;
        java.util.List<ItemStack> stock = village.stockSnapshot(world);
        net.minecraft.item.Item pick = profession().tools.get(0);
        for (net.minecraft.item.Item t : byPrice) {
            if (com.electrifiedded.helpfulvillagers.craft.CraftPlanner.plan(new ItemStack(t), 1, stock).ok()) { pick = t; break; }
        }
        if (existing != null) {
            if (existing.item.getItem() == pick) return;
            village.queue.remove(existing);
        }
        CraftOrder order = new CraftOrder(new ItemStack(pick), v.getDisplayName().getUnformattedText(), null, profession());
        // the village crafter makes tools for everybody (by day too); without one the order stays open
        java.util.UUID crafter = village.crafterFor(world, order.item, v);
        if (crafter != null) order.assignTo(crafter);
        village.addOrder(order);
    }
}
