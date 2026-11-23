package com.electrifiedded.helpfulvillagers.village;

import com.electrifiedded.helpfulvillagers.craft.CraftOrder;
import com.electrifiedded.helpfulvillagers.econ.Economy;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import net.minecraft.entity.EntityLivingBase;
import com.electrifiedded.archaiclib.storage.StorageAccess;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Everything Helpful Villagers remembers about one village: craft queue, economy, player credit accounts. */
public class VillageRecord {

    private static final int RESCAN_TICKS = 400;

    public BlockPos center;
    public int radius;
    public final List<CraftOrder> queue = new ArrayList<>();
    public final Map<UUID, Integer> accounts = new HashMap<>();
    public final Economy economy = new Economy();
    /** orders a villager is working on right now (not saved: a reload puts them back in the queue) */
    public final transient List<CraftOrder> active = new ArrayList<>();

    private transient List<GuildHall> halls = new ArrayList<>();
    private transient long lastScan = Long.MIN_VALUE;
    private transient boolean scanRequested = true;
    public transient EntityLivingBase lastAggressor;
    public transient long lastUsed;

    VillageRecord(BlockPos center, int radius) {
        this.center = center;
        this.radius = radius;
    }

    public AxisAlignedBB bounds() {
        return new AxisAlignedBB(center).grow(radius, Math.max(12, radius / 2), radius);
    }

    public boolean isInside(double x, double y, double z) {
        return bounds().contains(new net.minecraft.util.math.Vec3d(x, y, z));
    }

    public void requestScan() {
        scanRequested = true;
    }

    public void tick(World world) {
        long now = world.getTotalWorldTime();
        if (scanRequested || now - lastScan >= RESCAN_TICKS) {
            halls = HallScanner.scan(world, bounds().grow(24));
            lastScan = now;
            scanRequested = false;
        }
        if (economy.surveyRunning()) economy.tickSurvey(world);
        else if (!economy.isReady()) economy.startSurvey(center, Math.max(32, radius), world);
        if (lastAggressor != null && (!lastAggressor.isEntityAlive() || !isInside(lastAggressor.posX, lastAggressor.posY, lastAggressor.posZ))) {
            lastAggressor = null;
        }
    }

    public List<GuildHall> halls() {
        return halls;
    }

    public List<GuildHall> halls(Profession p) {
        List<GuildHall> out = new ArrayList<>();
        for (GuildHall h : halls) if (h.profession == p) out.add(h);
        return out;
    }

    public GuildHall nearestHall(Profession p, BlockPos from) {
        GuildHall best = null;
        double bd = Double.MAX_VALUE;
        for (GuildHall h : halls) {
            if (h.profession != p) continue;
            double d = h.door.distanceSq(from);
            if (d < bd) { bd = d; best = h; }
        }
        return best;
    }

    /** Hall that contains or is very close to the given position (used to re-find a villager's hall after a rescan). */
    public GuildHall hallAt(Profession p, BlockPos door) {
        for (GuildHall h : halls) if (h.profession == p && h.door.equals(door)) return h;
        return null;
    }

    public Set<Profession> unlocked() {
        Set<Profession> set = EnumSet.of(Profession.VILLAGER);
        for (GuildHall h : halls) set.add(h.profession);
        return set;
    }

    /** Every storage position of the village, the preferred hall first, without duplicates. */
    public List<BlockPos> storagePositions(GuildHall preferred) {
        java.util.LinkedHashSet<BlockPos> out = new java.util.LinkedHashSet<>();
        if (preferred != null) out.addAll(preferred.chests);
        for (GuildHall h : halls) out.addAll(h.chests);
        return new ArrayList<>(out);
    }

    /** Item handlers of all hall storages of the village (each block once). */
    public List<IItemHandler> allChests(World world) {
        List<IItemHandler> out = new ArrayList<>();
        for (BlockPos p : storagePositions(null)) {
            IItemHandler h = StorageAccess.handler(world, p);
            if (h != null) out.add(h);
        }
        return out;
    }

    public List<ItemStack> stockSnapshot(World world) {
        List<ItemStack> out = new ArrayList<>();
        for (IItemHandler h : allChests(world)) out.addAll(StorageAccess.contents(h));
        return out;
    }

    /** Finds a hall storage holding a matching item, preferring the given hall. */
    public BlockPos findInChests(World world, Predicate<ItemStack> filter, GuildHall preferred) {
        return findInChests(world, filter, preferred, null);
    }

    /** Same, picking the storage nearest to {@code from} (when given) inside each tier. */
    public BlockPos findInChests(World world, Predicate<ItemStack> filter, GuildHall preferred, BlockPos from) {
        return findInChests(world, filter, preferred, from, p -> true);
    }

    public BlockPos findInChests(World world, Predicate<ItemStack> filter, GuildHall preferred, BlockPos from, Predicate<BlockPos> allowed) {
        if (preferred != null) {
            BlockPos p = nearestMatching(world, preferred.chests, from, h -> StorageAccess.contains(h, filter), allowed);
            if (p != null) return p;
        }
        return nearestMatching(world, storagePositions(null), from, h -> StorageAccess.contains(h, filter), allowed);
    }

    /**
     * A storage that takes at least one of {@code stacks} (free slot or a stack to top up): the preferred hall
     * first, then any hall of the village.
     */
    public BlockPos chestAccepting(World world, java.util.List<ItemStack> stacks, GuildHall preferred) {
        return chestAccepting(world, stacks, preferred, null);
    }

    public BlockPos chestAccepting(World world, java.util.List<ItemStack> stacks, GuildHall preferred, BlockPos from) {
        if (stacks.isEmpty()) return null;
        Predicate<IItemHandler> takes = h -> {
            for (ItemStack s : stacks) if (StorageAccess.canAccept(h, s)) return true;
            return false;
        };
        if (preferred != null) {
            BlockPos p = nearestMatching(world, preferred.chests, from, takes);
            if (p != null) return p;
        }
        return nearestMatching(world, storagePositions(null), from, takes);
    }

    private static BlockPos nearestMatching(World world, List<BlockPos> candidates, BlockPos from, Predicate<IItemHandler> test) {
        return nearestMatching(world, candidates, from, test, p -> true);
    }

    private static BlockPos nearestMatching(World world, List<BlockPos> candidates, BlockPos from, Predicate<IItemHandler> test, Predicate<BlockPos> allowed) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : candidates) {
            double d = from == null ? 0 : p.distanceSq(from);
            if (d >= bd || !allowed.test(p)) continue;
            IItemHandler h = StorageAccess.handler(world, p);
            if (h == null || !test.test(h)) continue;
            best = p;
            bd = d;
            if (from == null) break;
        }
        return best;
    }

    /** All hall storages of the village within {@code r} blocks of {@code p}, nearest first (double chests, chest walls). */
    public java.util.List<BlockPos> chestsNear(BlockPos p, double r) {
        java.util.List<BlockPos> out = new ArrayList<>();
        for (BlockPos c : storagePositions(null)) if (c.distanceSq(p) <= r * r) out.add(c);
        out.sort(java.util.Comparator.comparingDouble(c -> c.distanceSq(p)));
        return out;
    }

    /** A storage with a free slot: first in the preferred hall, then anywhere in the village. */
    public BlockPos chestWithRoom(World world, GuildHall preferred) {
        if (preferred != null) {
            BlockPos p = preferred.chestWithRoom(world);
            if (p != null) return p;
        }
        for (GuildHall h : halls) {
            if (h == preferred) continue;
            BlockPos p = h.chestWithRoom(world);
            if (p != null) return p;
        }
        return null;
    }

    // --- craft queue ----------------------------------------------------------------------------------

    /**
     * A village crafter (crafter profession first, then anybody else who knows the recipe) that can make
     * {@code item}, other than {@code except}; null when there is none. Least busy one first.
     */
    public java.util.UUID crafterFor(World world, ItemStack item, com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager except) {
        com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager best = null;
        int bestScore = Integer.MAX_VALUE;
        for (com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager o : world.getEntitiesWithinAABB(
                com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager.class, bounds().grow(64, 32, 64))) {
            if (o == except || !o.isEntityAlive() || o.isChild() || o.village() != this) continue;
            if (o.getJob() != Profession.CRAFTER) continue;
            if (!o.canCraft(item)) continue;
            int busy = 0;
            for (CraftOrder q : queue) if (o.getUniqueID().equals(q.assignee)) busy++;
            for (CraftOrder q : active) if (o.getUniqueID().equals(q.assignee)) busy++;
            if (busy < bestScore) { bestScore = busy; best = o; }
        }
        return best == null ? null : best.getUniqueID();
    }

    public void addOrder(CraftOrder order) {
        if (order.byPlayer()) {
            int i = 0;
            while (i < queue.size() && queue.get(i).byPlayer()) i++;
            queue.add(i, order);
        } else {
            queue.add(order);
        }
    }

    public boolean hasVillagerOrder(Profession forProf, ItemStack item) {
        for (CraftOrder o : active) {
            if (!o.byPlayer() && o.forProfession == forProf && InventoryUtil.same(o.item, item)) return true;
        }
        for (CraftOrder o : queue) {
            if (!o.byPlayer() && o.forProfession == forProf && InventoryUtil.same(o.item, item)) return true;
        }
        return false;
    }

    // --- accounts -------------------------------------------------------------------------------------

    public int account(UUID player) {
        return accounts.getOrDefault(player, 0);
    }

    public void deposit(UUID player, int amount) {
        accounts.merge(player, amount, Integer::sum);
    }

    public boolean withdraw(UUID player, int amount) {
        int cur = account(player);
        if (amount < 0 || cur < amount) return false;
        accounts.put(player, cur - amount);
        return true;
    }

    // --- persistence ----------------------------------------------------------------------------------

    NBTTagCompound write() {
        NBTTagCompound t = new NBTTagCompound();
        t.setTag("Center", NBTUtil.createPosTag(center));
        t.setInteger("Radius", radius);
        NBTTagList q = new NBTTagList();
        for (CraftOrder o : queue) q.appendTag(o.write());
        t.setTag("Queue", q);
        NBTTagList acc = new NBTTagList();
        for (Map.Entry<UUID, Integer> e : accounts.entrySet()) {
            NBTTagCompound a = new NBTTagCompound();
            a.setUniqueId("Id", e.getKey());
            a.setInteger("Credits", e.getValue());
            acc.appendTag(a);
        }
        t.setTag("Accounts", acc);
        t.setTag("Economy", economy.write());
        return t;
    }

    static VillageRecord read(NBTTagCompound t) {
        VillageRecord r = new VillageRecord(NBTUtil.getPosFromTag(t.getCompoundTag("Center")), t.getInteger("Radius"));
        NBTTagList q = t.getTagList("Queue", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < q.tagCount(); i++) {
            CraftOrder o = CraftOrder.read(q.getCompoundTagAt(i));
            if (o != null) r.queue.add(o);
        }
        NBTTagList acc = t.getTagList("Accounts", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < acc.tagCount(); i++) {
            NBTTagCompound a = acc.getCompoundTagAt(i);
            r.accounts.put(a.getUniqueId("Id"), a.getInteger("Credits"));
        }
        r.economy.read(t.getCompoundTag("Economy"));
        return r;
    }
}
