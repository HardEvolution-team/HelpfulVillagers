package com.electrifiedded.helpfulvillagers.ai;

import com.electrifiedded.archaiclib.crafting.RecipeGrid;
import com.electrifiedded.helpfulvillagers.craft.CraftOrder;
import com.electrifiedded.helpfulvillagers.craft.CraftPlan;
import com.electrifiedded.helpfulvillagers.craft.CraftPlanner;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.InventoryUtil;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import net.minecraft.entity.player.EntityPlayer;
import com.electrifiedded.archaiclib.storage.StorageAccess;
import com.electrifiedded.archaiclib.storage.StorageAnimator;
import net.minecraftforge.items.IItemHandler;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.util.Constants;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Carries out one craft order: collect the planned materials from the hall chests, smelt in a hall
 * furnace, craft at a hall workbench, then deliver the result to the right hall.
 */
public class CraftTask {

    private enum Stage { COLLECT, STEPS, DELIVER }

    private static final int CRAFT_TICKS = 20;

    private final EntityHelpfulVillager v;
    private final World world;
    public final CraftOrder order;
    private final List<CraftPlan.Material> toCollect;
    private final List<CraftPlan.Step> steps;
    /** what the villager carries for this order */
    public final List<ItemStack> bag = new ArrayList<>();
    private Stage stage = Stage.COLLECT;
    private BlockPos target;
    private int timer;
    private int smeltWanted;
    private int smeltGot;
    private int moveTimeout;
    /** crafts of the current step already done */
    private int stepDone;
    private int refetches;
    /** further villager orders done on the same trip (same requester profession and assignee) */
    private final List<CraftOrder> extra = new ArrayList<>();

    private static final int MAX_BATCH = 6;

    private CraftTask(EntityHelpfulVillager v, CraftOrder order, CraftPlan plan) {
        this.v = v;
        this.world = v.world;
        this.order = order;
        this.toCollect = new ArrayList<>(plan.materials);
        this.steps = new ArrayList<>(plan.steps);
    }

    /** Picks the first order this villager can make with what the village has in store. */
    public static CraftTask tryStart(EntityHelpfulVillager v, boolean includeVillagerOrders) {
        VillageRecord village = v.village();
        if (village == null || v.hall() == null || village.queue.isEmpty()) return null;
        if (!v.isCrafter()) return null;
        int tried = 0;
        List<ItemStack> stock = null;
        for (CraftOrder o : village.queue) {
            // villager orders wait for the night, except the ones a villager placed for itself (miner's torches)
            if (!o.byPlayer() && !includeVillagerOrders && !v.getUniqueID().equals(o.assignee)) continue;
            if (!o.isFor(v.getUniqueID())) continue;
            if (!v.canCraft(o.item)) continue;
            if (++tried > 4) break;
            if (stock == null) stock = village.stockSnapshot(v.world);
            CraftPlan plan = CraftPlanner.plan(o.item, o.item.getCount(), stock);
            if (!plan.ok()) {
                o.missing = plan.missing;
                continue;
            }
            // no station anywhere in the village: show it as missing so the player knows what to build
            if (needsWorkbench(plan) && findStation(village, v, true) == null) {
                o.missing = single(new ItemStack(net.minecraft.init.Blocks.CRAFTING_TABLE));
                continue;
            }
            if (needsFurnace(plan) && findStation(village, v, false) == null) {
                o.missing = single(new ItemStack(net.minecraft.init.Blocks.FURNACE));
                continue;
            }
            o.missing = new ArrayList<>();
            village.queue.remove(o);
            village.active.add(o);
            CraftTask task = new CraftTask(v, o, plan);
            task.batch(village, stock, plan, includeVillagerOrders);
            return task;
        }
        return null;
    }

    /**
     * Takes more queued villager orders of the same kind (same profession asking, same assignee) along on this
     * trip: all materials are collected in one round of the chests, everything is crafted at one bench and
     * delivered together. A builder that needs planks, stairs, a door and fences no longer sends the crafter
     * to the chest, the bench and back once per item.
     */
    private void batch(VillageRecord village, List<ItemStack> stock, CraftPlan first, boolean includeVillagerOrders) {
        if (order.byPlayer()) return;
        List<ItemStack> left = new ArrayList<>();
        for (ItemStack s : stock) left.add(s.copy());
        reserve(left, first);
        boolean bench = findStation(village, v, true) != null, furnace = findStation(village, v, false) != null;
        for (CraftOrder o : new ArrayList<>(village.queue)) {
            if (extra.size() >= MAX_BATCH - 1) break;
            if (o.byPlayer() || o.forProfession != order.forProfession || !java.util.Objects.equals(o.assignee, order.assignee)) continue;
            if (!includeVillagerOrders && !v.getUniqueID().equals(o.assignee)) continue;
            if (!o.isFor(v.getUniqueID()) || !v.canCraft(o.item)) continue;
            CraftPlan plan = CraftPlanner.plan(o.item, o.item.getCount(), left);
            if (!plan.ok() || needsWorkbench(plan) && !bench || needsFurnace(plan) && !furnace) continue;
            reserve(left, plan);
            o.missing = new ArrayList<>();
            village.queue.remove(o);
            village.active.add(o);
            extra.add(o);
            toCollect.addAll(plan.materials);
            steps.addAll(plan.steps);
        }
        if (!extra.isEmpty()) {
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[craft] {} batch: {} + {}", v.getEntityId(), order.item, extra.size());
        }
    }

    /** Takes what a plan collects out of the stock list, so the next plan does not count on it too. */
    private static void reserve(List<ItemStack> stock, CraftPlan plan) {
        for (CraftPlan.Material m : plan.materials) {
            int n = m.amount;
            for (ItemStack s : stock) {
                if (n <= 0) break;
                if (s.isEmpty() || !m.filter.test(s)) continue;
                int t = Math.min(n, s.getCount());
                s.shrink(t);
                n -= t;
            }
        }
        stock.removeIf(ItemStack::isEmpty);
    }

    /** All orders of this trip, the first one first. */
    private List<CraftOrder> orders() {
        List<CraftOrder> all = new ArrayList<>();
        all.add(order);
        all.addAll(extra);
        return all;
    }

    private static List<ItemStack> single(ItemStack s) {
        List<ItemStack> l = new ArrayList<>();
        l.add(s);
        return l;
    }

    private static boolean needsWorkbench(CraftPlan plan) {
        for (CraftPlan.Step s : plan.steps) if (!s.isSmelting()) return true;
        return false;
    }

    private static boolean needsFurnace(CraftPlan plan) {
        for (CraftPlan.Step s : plan.steps) if (s.isSmelting()) return true;
        return false;
    }

    /** Nearest workbench (or furnace) of the village, own hall first. */
    private static BlockPos findStation(VillageRecord village, EntityHelpfulVillager v, boolean bench) {
        GuildHall own = v.hall();
        if (own != null) {
            List<BlockPos> l = bench ? own.workbenches : own.furnaces;
            if (!l.isEmpty()) return l.get(0);
        }
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (GuildHall h : village.halls()) {
            for (BlockPos p : bench ? h.workbenches : h.furnaces) {
                double d = p.distanceSq(v.getPosition());
                if (d < bd) { bd = d; best = p; }
            }
        }
        return best;
    }

    /** Remaining materials still to fetch (for the craft status screen). */
    public List<ItemStack> stillNeeded() {
        List<ItemStack> out = new ArrayList<>();
        for (CraftPlan.Material m : toCollect) {
            ItemStack s = m.display.copy();
            s.setCount(m.amount);
            out.add(s);
        }
        return out;
    }

    // --- running --------------------------------------------------------------------------------------

    /** @return false when finished or given up */
    public boolean tick() {
        VillageRecord village = v.village();
        v.job().status = "craft:" + stage + " steps=" + steps.size() + " collect=" + toCollect.size() + " target=" + target;
        if (village == null) { abort(); return false; }
        switch (stage) {
            case COLLECT: return collect(village);
            case STEPS: return runSteps(village);
            default: return deliver(village);
        }
    }

    /** Walks with the job's own path planner (stairs, doors, digging rules), not the vanilla navigator. */
    private boolean walk(BlockPos p) {
        if (v.isNear(p, 2.5) || v.job().walkTo(p, 2.5)) {
            v.getNavigator().clearPath();
            moveTimeout = 0;
            return true;
        }
        if (++moveTimeout > 20 * 60 || v.job().walkFailed(p, 400) && v.isNear(p, 5)) {
            // could not reach it in a minute: pretend we got there rather than looping forever
            moveTimeout = 0;
            return true;
        }
        return false;
    }

    private boolean collect(VillageRecord village) {
        if (toCollect.isEmpty()) {
            stage = Stage.STEPS;
            target = null;
            return true;
        }
        CraftPlan.Material m = toCollect.get(0);
        if (target == null) {
            target = village.findInChests(world, m.filter, v.hall(), v.getPosition());
            if (target == null) { abort(); return false; }
        }
        if (!walk(target)) return true;
        BlockPos from = target;
        target = null;
        // everything this chest (and the ones right next to it) has for the whole list, not one material per walk
        List<BlockPos> here = village.chestsNear(from, 3.0);
        if (!here.contains(from)) here.add(0, from);
        for (BlockPos cp : here) {
            IItemHandler storage = StorageAccess.handler(world, cp);
            if (storage == null) continue;
            boolean any = false;
            for (CraftPlan.Material mat : toCollect) {
                while (mat.amount > 0) {
                    ItemStack got = StorageAccess.extract(storage, mat.filter, mat.amount);
                    if (got.isEmpty()) break;
                    mat.amount -= got.getCount();
                    bag.add(got);
                    any = true;
                }
            }
            if (any) StorageAnimator.open(world, cp, 20);
        }
        v.swing();
        toCollect.removeIf(mat -> mat.amount <= 0);
        return true;
    }

    private boolean runSteps(VillageRecord village) {
        if (steps.isEmpty()) {
            stage = Stage.DELIVER;
            target = null;
            return true;
        }
        CraftPlan.Step step = steps.get(0);
        if (target == null) {
            target = findStation(village, v, !step.isSmelting());
            if (target == null) { abort(); return false; }
            timer = 0;
            smeltWanted = -1;
        }
        if (!walk(target)) return true;
        v.getLookHelper().setLookPosition(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.5, 30F, 30F);
        if (step.isSmelting()) return smelt(village, step);
        if (timer++ % 5 == 0) v.swing();
        if (timer < CRAFT_TICKS) return true;
        int r = craft(village, step);
        if (r == CRAFT_FAILED) {
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[craft] {} failed step {}x{} (done {}), missing {}, bag {}",
                    v.getEntityId(), step.times, step.output(), stepDone, lastMissing, bag);
            abort();
            return false;
        }
        if (r == CRAFT_REFETCH) {
            // a crafting tool wore out mid-batch: fetch another one, then carry on with this step
            stage = Stage.COLLECT;
            target = null;
            return true;
        }
        steps.remove(0);
        stepDone = 0;
        target = null;
        return true;
    }

    private String lastMissing;

    private static final int CRAFT_DONE = 0, CRAFT_FAILED = 1, CRAFT_REFETCH = 2;

    /**
     * Runs the remaining crafts of a step the way a crafting table would (recipe layout, crafting result,
     * remaining items), so NBT/charge transfer and reusable tools behave like for a player. Recipes that
     * refuse a simulated grid fall back to plain ingredient counting.
     */
    private int craft(VillageRecord village, CraftPlan.Step step) {
        while (stepDone < step.times) {
            RecipeGrid.Result r = RecipeGrid.craftOnce(step.recipe, world, bag);
            if (r.ok()) {
                bag.add(r.output);
                stepDone++;
                continue;
            }
            lastMissing = r.missing == null ? "refused=" + r.refused : java.util.Arrays.toString(r.missing.getMatchingStacks());
            if (r.refused) return craftByCounting(step, step.times - stepDone) ? CRAFT_DONE : CRAFT_FAILED;
            if (r.missing != null && RecipeGrid.isReusable(r.missing) && refetches++ < 8) {
                Ingredient tool = r.missing;
                if (village.findInChests(world, tool::apply, v.hall()) != null) {
                    ItemStack d = RecipeGrid.example(tool);
                    toCollect.add(new CraftPlan.Material(tool::apply, d, 1));
                    return CRAFT_REFETCH;
                }
            }
            return CRAFT_FAILED;
        }
        return CRAFT_DONE;
    }

    private boolean craftByCounting(CraftPlan.Step step, int times) {
        for (Ingredient ing : step.ingredients()) {
            List<ItemStack> used = takeFromBag(InventoryUtil.matching(ing), RecipeGrid.amountForBatch(ing, times));
            if (used == null) return false;
            for (ItemStack u : used) {
                if (RecipeGrid.isReusable(u)) { bag.add(u); continue; }
                ItemStack container = ForgeHooks.getContainerItem(u);
                if (!container.isEmpty()) {
                    container.setCount(u.getCount());
                    bag.add(container);
                }
            }
        }
        ItemStack out = step.recipe.getRecipeOutput().copy();
        out.setCount(out.getCount() * times);
        bag.add(out);
        stepDone = step.times;
        return true;
    }

    /** Removes n matching items from the bag; null (and nothing removed) if there are not enough. */
    private List<ItemStack> takeFromBag(Predicate<ItemStack> filter, int n) {
        int have = 0;
        for (ItemStack s : bag) if (filter.test(s)) have += s.getCount();
        if (have < n) return null;
        List<ItemStack> used = new ArrayList<>();
        for (ItemStack s : bag) {
            if (n <= 0) break;
            if (s.isEmpty() || !filter.test(s)) continue;
            int t = Math.min(n, s.getCount());
            used.add(s.splitStack(t));
            n -= t;
        }
        bag.removeIf(ItemStack::isEmpty);
        return used;
    }

    private boolean smelt(VillageRecord village, CraftPlan.Step step) {
        TileEntity te = world.getTileEntity(target);
        if (!(te instanceof TileEntityFurnace)) { abort(); return false; }
        TileEntityFurnace furnace = (TileEntityFurnace) te;
        ItemStack expected = step.output();
        if (smeltWanted < 0) {
            // load the furnace once: input and enough fuel for the whole batch
            ItemStack in = furnace.getStackInSlot(0);
            ItemStack out = furnace.getStackInSlot(2);
            if ((!in.isEmpty() && !InventoryUtil.same(in, step.smeltInput)) || (!out.isEmpty() && !InventoryUtil.same(out, expected))) {
                if (timer++ > 20 * 30) { abort(); return false; }
                return true; // someone else is using it; wait a bit
            }
            List<ItemStack> inputs = takeFromBag(InventoryUtil.matching(step.smeltInput), step.times);
            if (inputs == null) { abort(); return false; }
            if (!addFuel(village, furnace, step.times * 200)) {
                for (ItemStack i : inputs) bag.add(i);
                abort();
                return false;
            }
            ItemStack load = inputs.get(0).copy();
            load.setCount(0);
            for (ItemStack i : inputs) load.grow(i.getCount());
            if (in.isEmpty()) furnace.setInventorySlotContents(0, load);
            else in.grow(load.getCount());
            smeltWanted = expected.getCount();
            smeltGot = 0;
            timer = 0;
            v.swing();
            return true;
        }
        if (++timer % 20 == 0) {
            ItemStack out = furnace.getStackInSlot(2);
            if (!out.isEmpty() && InventoryUtil.same(out, expected)) {
                int take = Math.min(out.getCount(), smeltWanted - smeltGot);
                bag.add(furnace.decrStackSize(2, take));
                smeltGot += take;
            }
        }
        if (smeltGot >= smeltWanted) {
            steps.remove(0);
            target = null;
            return true;
        }
        if (timer > step.times * 200 + 20 * 40) { abort(); return false; }
        return true;
    }

    /** Fuel comes from any hall chest; returns false if the village has none. */
    private boolean addFuel(VillageRecord village, TileEntityFurnace furnace, int burnTicks) {
        int have = furnace.getField(0);
        ItemStack slot = furnace.getStackInSlot(1);
        if (!slot.isEmpty()) have += TileEntityFurnace.getItemBurnTime(slot) * slot.getCount();
        if (have >= burnTicks) return true;
        for (IItemHandler chest : village.allChests(world)) {
            for (int i = 0; i < chest.getSlots() && have < burnTicks; i++) {
                ItemStack s = chest.getStackInSlot(i);
                int per = TileEntityFurnace.getItemBurnTime(s);
                if (s.isEmpty() || per <= 0 || s.getItem().hasContainerItem(s)) continue;
                if (!slot.isEmpty() && !InventoryUtil.canMerge(slot, s)) continue;
                int need = Math.min(s.getCount(), (burnTicks - have + per - 1) / per);
                need = Math.min(need, s.getMaxStackSize() - (slot.isEmpty() ? 0 : slot.getCount()));
                if (need <= 0) continue;
                ItemStack fuel = chest.extractItem(i, need, false);
                if (fuel.isEmpty()) continue;
                if (slot.isEmpty()) {
                    furnace.setInventorySlotContents(1, fuel);
                    slot = furnace.getStackInSlot(1);
                } else {
                    slot.grow(fuel.getCount());
                }
                have += per * fuel.getCount();
            }
            if (have >= burnTicks) return true;
        }
        return have >= burnTicks;
    }

    private boolean deliver(VillageRecord village) {
        if (!order.byPlayer() && order.forProfession == v.getJob() && v.getUniqueID().equals(order.assignee)) {
            // made for itself: straight into the own bag
            for (CraftOrder o : orders()) {
                List<ItemStack> made = takeFromBag(InventoryUtil.matchingVariant(o.item), o.item.getCount());
                if (made != null) for (ItemStack m : made) v.inventory.addOrDrop(m);
                village.active.remove(o);
            }
            for (ItemStack s : bag) v.inventory.addOrDrop(s);
            bag.clear();
            v.swing();
            return false;
        }
        GuildHall dest = order.byPlayer() || order.forProfession == null ? v.hall()
                : village.nearestHall(order.forProfession, v.getPosition());
        if (dest == null) dest = v.hall();
        if (dest == null) { abort(); return false; }
        if (target == null) {
            target = dest.chestAccepting(world, order.item);
            if (target == null) target = dest.chestWithRoom(world);
            if (target == null) target = dest.chests.isEmpty() ? dest.entrance : dest.chests.get(0);
        }
        if (!walk(target)) return true;
        ItemStack result = ItemStack.EMPTY;
        for (CraftOrder o : orders()) {
            List<ItemStack> made = takeFromBag(InventoryUtil.matchingVariant(o.item), o.item.getCount());
            if (made != null) {
                for (ItemStack m : made) {
                    ItemStack rest = dest.store(world, m, target);
                    if (!rest.isEmpty()) v.inventory.addOrDrop(rest);
                }
                if (o == order) result = order.item.copy();
            }
            com.electrifiedded.helpfulvillagers.HelpfulVillagers.LOG.debug("[craft] {} delivered {} -> {} (made: {})", v.getEntityId(), o.item, dest.door, made != null);
            village.active.remove(o);
        }
        for (ItemStack s : bag) v.inventory.addOrDrop(s);
        bag.clear();
        v.swing();
        if (order.byPlayer() && !result.isEmpty()) {
            EntityPlayer p = world.getPlayerEntityByUUID(order.player);
            if (p != null) {
                p.sendMessage(new TextComponentTranslation("helpfulvillagers.msg.order_ready", result.getCount(),
                        result.getTextComponent(), v.getDisplayName(), dest.door.getX(), dest.door.getY(), dest.door.getZ()));
            }
        }
        return false;
    }

    /** Gives everything back and puts the order back at the front of the queue. */
    public void abort() {
        for (ItemStack s : bag) if (!s.isEmpty()) v.inventory.addOrDrop(s);
        bag.clear();
        VillageRecord village = v.village();
        if (village != null) {
            List<CraftOrder> all = orders();
            for (int i = all.size() - 1; i >= 0; i--) {
                CraftOrder o = all.get(i);
                village.active.remove(o);
                if (!village.queue.contains(o)) village.queue.add(0, o);
            }
        }
        if (v.craftTask == this) v.craftTask = null;
    }

    // --- persistence: a half-done order is simply restarted after a reload ----------------------------

    public NBTTagCompound write() {
        NBTTagCompound t = new NBTTagCompound();
        t.setTag("Order", order.write());
        NBTTagList ex = new NBTTagList();
        for (CraftOrder o : extra) ex.appendTag(o.write());
        t.setTag("Extra", ex);
        NBTTagList b = new NBTTagList();
        for (ItemStack s : bag) if (!s.isEmpty()) b.appendTag(s.writeToNBT(new NBTTagCompound()));
        t.setTag("Bag", b);
        return t;
    }

    public static CraftTask restore(EntityHelpfulVillager v, NBTTagCompound t) {
        NBTTagList b = t.getTagList("Bag", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < b.tagCount(); i++) v.inventory.addOrDrop(new ItemStack(b.getCompoundTagAt(i)));
        CraftOrder o = CraftOrder.read(t.getCompoundTag("Order"));
        if (v.village() != null) {
            NBTTagList ex = t.getTagList("Extra", Constants.NBT.TAG_COMPOUND);
            for (int i = ex.tagCount() - 1; i >= 0; i--) {
                CraftOrder e = CraftOrder.read(ex.getCompoundTagAt(i));
                if (e != null) v.village().queue.add(0, e);
            }
            if (o != null) v.village().queue.add(0, o);
        }
        return null;
    }
}
