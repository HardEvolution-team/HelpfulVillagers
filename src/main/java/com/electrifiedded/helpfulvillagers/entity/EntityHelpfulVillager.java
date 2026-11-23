package com.electrifiedded.helpfulvillagers.entity;

import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.Messages;
import com.electrifiedded.helpfulvillagers.ai.AIFollowLeader;
import com.electrifiedded.helpfulvillagers.ai.AIGuardMelee;
import com.electrifiedded.helpfulvillagers.ai.AIGuardRanged;
import com.electrifiedded.helpfulvillagers.ai.AIGuardTarget;
import com.electrifiedded.helpfulvillagers.ai.AIMate;
import com.electrifiedded.helpfulvillagers.ai.AIWork;
import com.electrifiedded.helpfulvillagers.ai.CraftTask;
import com.electrifiedded.helpfulvillagers.ai.job.Job;
import com.electrifiedded.helpfulvillagers.craft.RecipeIndex;
import com.electrifiedded.helpfulvillagers.network.Net;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.InventoryUtil;
import com.electrifiedded.helpfulvillagers.village.VillageManager;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityAgeable;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.ai.EntityAIAvoidEntity;
import net.minecraft.entity.ai.EntityAIHurtByTarget;
import net.minecraft.entity.ai.EntityAIMoveIndoors;
import net.minecraft.entity.ai.EntityAIRestrictOpenDoor;
import net.minecraft.entity.ai.EntityAISwimming;
import net.minecraft.entity.ai.EntityAIWanderAvoidWater;
import net.minecraft.entity.ai.EntityAIWatchClosest;
import net.minecraft.entity.ai.EntityAIWatchClosest2;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.monster.EntityZombie;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.network.datasync.DataParameter;
import net.minecraft.network.datasync.DataSerializers;
import net.minecraft.network.datasync.EntityDataManager;
import net.minecraft.pathfinding.PathNavigateGround;
import net.minecraft.util.DamageSource;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A villager that works. Unlike the original (one entity class per job, swapped on every job change)
 * this is one entity whose job is a synced value; behaviour lives in a {@link Job} object.
 */
public class EntityHelpfulVillager extends EntityVillager {

    private static final DataParameter<Integer> JOB = EntityDataManager.createKey(EntityHelpfulVillager.class, DataSerializers.VARINT);
    private static final DataParameter<Integer> LEADER = EntityDataManager.createKey(EntityHelpfulVillager.class, DataSerializers.VARINT);

    public final VillagerInventory inventory = new VillagerInventory(this);
    /** items this villager was taught to craft in addition to its job's list */
    public final List<ItemStack> taught = new ArrayList<>();
    /** base-list items this villager was told to forget (per villager edit of the job's list) */
    public final List<ItemStack> forgotten = new ArrayList<>();

    private Job job;
    private VillageRecord village;
    private BlockPos savedVillage;
    private GuildHall hall;
    private BlockPos savedHallDoor;
    private Entity leader;
    private UUID leaderId;
    public CraftTask craftTask;
    private NBTTagCompound pendingJobData;
    private NBTTagCompound pendingCraftData;
    private int pickupRadius = 1;
    private boolean wasDay;
    /** /hvdebug walk target (dev) */
    public BlockPos debugWalk;

    public EntityHelpfulVillager(World world) {
        super(world);
        setCanPickUpLoot(false);
        stepHeight = 1.0F;
        // jumps when a step-up is blocked, no spinning round a target straight above/below
        moveHelper = new com.electrifiedded.archaiclib.ai.SmartMoveHelper(this);
        ((PathNavigateGround) getNavigator()).setBreakDoors(true);
        ((PathNavigateGround) getNavigator()).setEnterDoors(true);
        setDropChance(net.minecraft.inventory.EntityEquipmentSlot.MAINHAND, 2.0F);
        for (net.minecraft.inventory.EntityEquipmentSlot s : VillagerInventory.EQUIPMENT) setDropChance(s, 2.0F);
    }

    @Override
    protected net.minecraft.pathfinding.PathNavigate createNavigator(World worldIn) {
        // no walking over tree tops, opens doors and fence gates (and closes them), unsticks itself
        return new com.electrifiedded.archaiclib.ai.SmartGroundNavigator(this, worldIn);
    }

    public com.electrifiedded.archaiclib.ai.SmartGroundNavigator smartNavigator() {
        return (com.electrifiedded.archaiclib.ai.SmartGroundNavigator) getNavigator();
    }

    /** Villagers do not shove each other around: no more jams in doorways and two-wide halls. */
    @Override
    protected void collideWithEntity(Entity other) {
        if (other instanceof EntityHelpfulVillager) return;
        super.collideWithEntity(other);
    }

    @Override
    protected void entityInit() {
        super.entityInit();
        dataManager.register(JOB, 0);
        dataManager.register(LEADER, -1);
    }

    @Override
    protected void applyEntityAttributes() {
        super.applyEntityAttributes();
        getAttributeMap().registerAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).setBaseValue(1.0D);
        getEntityAttribute(SharedMonsterAttributes.FOLLOW_RANGE).setBaseValue(48.0D);
    }

    @Override
    protected void initEntityAI() {
        // runs from the Entity constructor: no field access here
        tasks.addTask(0, new EntityAISwimming(this));
        tasks.addTask(1, new AvoidZombies(this));
        // cornered (no flee spot for AvoidZombies) or hit by anything else: run instead of standing there
        tasks.addTask(1, new net.minecraft.entity.ai.EntityAIPanic(this, 0.75D) {
            @Override
            public boolean shouldExecute() {
                return !getJob().isGuard() && fearsMonsters() && super.shouldExecute();
            }
        });
        tasks.addTask(2, new AIGuardRanged(this));
        tasks.addTask(2, new AIGuardMelee(this));
        tasks.addTask(3, new AIFollowLeader(this));
        tasks.addTask(4, new AIWork(this));
        tasks.addTask(5, new AIMate(this));
        tasks.addTask(6, new EntityAIMoveIndoors(this) {
            @Override
            public boolean shouldExecute() {
                return !hasWorkplace() && super.shouldExecute();
            }
        });
        tasks.addTask(7, new StayInAtNight(this));
        tasks.addTask(9, new EntityAIWatchClosest2(this, EntityPlayer.class, 3.0F, 1.0F));
        tasks.addTask(10, new EntityAIWanderAvoidWater(this, 0.6D));
        tasks.addTask(11, new EntityAIWatchClosest(this, EntityLivingBase.class, 8.0F));
        targetTasks.addTask(1, new GuardHurtBy(this));
        targetTasks.addTask(1, new SelfDefense(this));
        targetTasks.addTask(2, new AIGuardTarget(this));
    }

    /** Non-guards run from zombies like vanilla villagers; guards stand and fight. */
    private static final class AvoidZombies extends EntityAIAvoidEntity<EntityZombie> {
        private final EntityHelpfulVillager v;

        AvoidZombies(EntityHelpfulVillager v) {
            super(v, EntityZombie.class, 8.0F, 0.6D, 0.6D);
            this.v = v;
        }

        @Override
        public boolean shouldExecute() {
            return !v.getJob().isGuard() && v.fearsMonsters() && super.shouldExecute();
        }
    }

    /** Workers that {@link #defendsItself() defend themselves} strike back at whatever hit them. */
    private static final class SelfDefense extends EntityAIHurtByTarget {
        private final EntityHelpfulVillager v;

        SelfDefense(EntityHelpfulVillager v) {
            super(v, false);
            this.v = v;
        }

        @Override
        public boolean shouldExecute() {
            return !v.getJob().isGuard() && v.defendsItself() && !v.isChild() && super.shouldExecute();
        }

        @Override
        public boolean shouldContinueExecuting() {
            EntityLivingBase t = v.getAttackTarget();
            return t != null && v.defendsItself() && v.getDistanceSq(t) < 16 * 16 && super.shouldContinueExecuting();
        }

        /**
         * Without vanilla's home-distance check: a villager's "home" is the vanilla village radius, so a worker
         * out in a quarry or a forest would never strike back at what attacks it there.
         */
        @Override
        protected boolean isSuitableTarget(@javax.annotation.Nullable EntityLivingBase target, boolean includeInvincibles) {
            return isSuitableTarget(taskOwner, target, includeInvincibles, shouldCheckSight);
        }
    }

    /** Vanilla's night-time door lock, except while on an errand (crafting, following, guarding). */
    private static final class StayInAtNight extends EntityAIRestrictOpenDoor {
        private final EntityHelpfulVillager v;

        StayInAtNight(EntityHelpfulVillager v) {
            super(v);
            this.v = v;
        }

        private boolean busy() {
            // workers spend the night in their own hall; vanilla's door lock would trap them in whatever house
            // they happen to stand in (it forbids walking through any door until morning)
            return v.craftTask != null || v.hasLeader() || v.getJob().isGuard() || v.hasWorkplace();
        }

        @Override
        public boolean shouldExecute() {
            return !busy() && super.shouldExecute();
        }

        @Override
        public boolean shouldContinueExecuting() {
            return !busy() && super.shouldContinueExecuting();
        }
    }

    private static final class GuardHurtBy extends EntityAIHurtByTarget {
        private final EntityHelpfulVillager v;

        GuardHurtBy(EntityHelpfulVillager v) {
            super(v, true);
            this.v = v;
        }

        @Override
        public boolean shouldExecute() {
            return v.getJob().isGuard() && !(v.getRevengeTarget() instanceof EntityPlayer) && super.shouldExecute();
        }

        @Override
        protected boolean isSuitableTarget(@javax.annotation.Nullable EntityLivingBase target, boolean includeInvincibles) {
            return isSuitableTarget(taskOwner, target, includeInvincibles, shouldCheckSight);
        }
    }

    // --- job ------------------------------------------------------------------------------------------

    public Profession getJob() {
        return Profession.byId(dataManager.get(JOB));
    }

    public void setJob(Profession p) {
        if (p == getJob()) return;
        if (job != null) job.stop();
        if (craftTask != null) craftTask.abort();
        dataManager.set(JOB, p.ordinal());
        job = null;
        hall = null;
        savedHallDoor = null;
        if (!world.isRemote) {
            // a new job means the old tool goes into the bag
            ItemStack held = getHeldItemMainhand();
            if (!held.isEmpty() && !p.isTool(held)) {
                setHeldItem(EnumHand.MAIN_HAND, ItemStack.EMPTY);
                inventory.addOrDrop(held);
            }
            equipToolFromInventory();
        }
    }

    public Job job() {
        if (job == null || job.profession() != getJob()) {
            job = Job.create(this, getJob());
            if (pendingJobData != null) {
                job.read(pendingJobData);
                pendingJobData = null;
            }
        }
        return job;
    }

    public boolean hasTool() {
        ItemStack held = getHeldItemMainhand();
        if (getJob().isTool(held)) return true;
        // shovel in hand for the dirt, the pickaxe waiting in the bag
        return getJob().isSecondaryTool(held) && inventory.find(getJob()::isTool) >= 0;
    }

    /** Moves a valid tool from storage into the hand if the hand has none. */
    public boolean equipToolFromInventory() {
        if (hasTool()) return true;
        int slot = inventory.find(getJob()::isTool);
        if (slot < 0) return false;
        inventory.equipTool(slot);
        return true;
    }

    public List<ItemStack> knownCraftables() {
        Set<String> seen = new LinkedHashSet<>();
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack s : com.electrifiedded.helpfulvillagers.craft.RecipeLists.outputs(getJob())) {
            if (isForgotten(s)) continue;
            if (seen.add(RecipeIndex.variantKey(s))) out.add(s);
        }
        for (ItemStack t : taught) if (seen.add(RecipeIndex.variantKey(t))) out.add(t.copy());
        return out;
    }

    /** Whether the job's base list (minus what this villager forgot) covers the item. */
    public boolean knowsFromList(ItemStack stack) {
        return com.electrifiedded.helpfulvillagers.craft.RecipeLists.covers(getJob(), stack) && !isForgotten(stack);
    }

    private boolean isForgotten(ItemStack stack) {
        for (ItemStack f : forgotten) if (InventoryUtil.same(f, stack)) return true;
        return false;
    }

    public boolean canCraft(ItemStack stack) {
        if (knowsFromList(stack)) return true;
        for (ItemStack t : taught) if (InventoryUtil.sameVariant(t, stack)) return true;
        return false;
    }

    /** Has anything at all to craft (job list or taught recipes). */
    public boolean isCrafter() {
        return getJob() == Profession.CRAFTER || getJob().canCraft() || !taught.isEmpty();
    }

    /** Removes a recipe: taught ones are dropped, base-list ones are remembered as forgotten. */
    public boolean forget(ItemStack stack) {
        boolean changed = taught.removeIf(t -> InventoryUtil.sameVariant(t, stack));
        if (com.electrifiedded.helpfulvillagers.craft.RecipeLists.covers(getJob(), stack) && !isForgotten(stack)) {
            ItemStack f = stack.copy();
            f.setCount(1);
            f.setTagCompound(null);
            forgotten.add(f);
            changed = true;
        }
        return changed;
    }

    /** Learns a recipe output (also un-forgets a base-list item). */
    public boolean learn(ItemStack stack) {
        if (forgotten.removeIf(f -> InventoryUtil.same(f, stack))) return true;
        if (canCraft(stack)) return false;
        ItemStack t = stack.copy();
        t.setCount(1);
        taught.add(t);
        return true;
    }

    // --- village and hall -----------------------------------------------------------------------------

    public VillageRecord village() {
        return village;
    }

    public GuildHall hall() {
        return hall;
    }

    /** Has a job with a hall to go to (its nights belong to the hall, not to a vanilla house). */
    public boolean hasWorkplace() {
        return getJob().needsHall() && hall != null;
    }

    /** How far a worker may roam from its village (mines, forests, pastures) and still belong to it. */
    private static final int HOME_LEASH = 160;

    private void refreshHome() {
        VillageManager vm = VillageManager.get(world);
        BlockPos pos = new BlockPos(this);
        VillageRecord found = vm.find(world, pos);
        // out in the woods or down the mine: still a member of the home village (before, the job just
        // switched off as soon as the villager left the village area and it stood there forever)
        if (found == null && village == null && savedVillage != null) village = vm.recordNear(savedVillage, 24);
        if (found == null && village != null && horizontalDistSq(village.center) < sq(village.radius + HOME_LEASH)) {
            found = village;
            found.lastUsed = world.getTotalWorldTime();
        }
        village = found;
        if (village != null) savedVillage = village.center;
        if (village == null) { hall = null; return; }
        Profession p = getJob();
        if (!p.needsHall()) { hall = null; return; }
        GuildHall h = null;
        if (hall != null) h = village.hallAt(p, hall.door);
        if (h == null && savedHallDoor != null) h = village.hallAt(p, savedHallDoor);
        if (h == null) h = village.nearestHall(p, pos);
        hall = h;
        if (h != null) savedHallDoor = h.door;
    }

    private double horizontalDistSq(BlockPos p) {
        double dx = posX - (p.getX() + 0.5), dz = posZ - (p.getZ() + 0.5);
        return dx * dx + dz * dz;
    }

    private static double sq(double d) {
        return d * d;
    }

    // --- leader ---------------------------------------------------------------------------------------

    public Entity getLeader() {
        if (world.isRemote) {
            int id = dataManager.get(LEADER);
            return id < 0 ? null : world.getEntityByID(id);
        }
        return leader;
    }

    public boolean hasLeader() {
        return world.isRemote ? dataManager.get(LEADER) >= 0 : leader != null;
    }

    public void setLeader(Entity e) {
        leader = e;
        leaderId = e == null ? null : e.getUniqueID();
        dataManager.set(LEADER, e == null ? -1 : e.getEntityId());
        getNavigator().clearPath();
    }

    private void refreshLeader() {
        if (leader != null && (!leader.isEntityAlive() || leader.world != world)) {
            setLeader(null);
        }
        if (leader == null && leaderId != null && world instanceof net.minecraft.world.WorldServer) {
            Entity e = ((net.minecraft.world.WorldServer) world).getEntityFromUuid(leaderId);
            if (e != null && e.isEntityAlive()) setLeader(e);
        }
    }

    // --- ticking --------------------------------------------------------------------------------------

    @Override
    public void onLivingUpdate() {
        updateArmSwingProgress();
        super.onLivingUpdate();
        if (world.isRemote) return;
        if (ticksExisted % 40 == 1 || (village == null && ticksExisted % 10 == 0)) refreshHome();
        if (ticksExisted % 20 == 7) refreshLeader();
        EntityLivingBase target = getAttackTarget();
        if (target != null && (!target.isEntityAlive() || target.world != world || getDistanceSq(target) > 48 * 48)) setAttackTarget(null);
        if (ticksExisted % 5 == 0) pickUpItems();
        if (ticksExisted % 100 == 0 && getHealth() < getMaxHealth()) heal(1.0F);
        if (ticksExisted % 60 == 13) {
            equipToolFromInventory();
            if (getJob().isGuard() || getJob().isGatherer()) inventory.equipBestArmor();
        }
        boolean day = world.isDaytime();
        if (day && !wasDay) job().onNewDay();
        wasDay = day;
        if (pendingCraftData != null && village != null) {
            craftTask = CraftTask.restore(this, pendingCraftData);
            pendingCraftData = null;
        }
    }

    public void setPickupRadius(int r) {
        pickupRadius = r;
    }

    private void pickUpItems() {
        if (isChild() || !isEntityAlive()) return;
        AxisAlignedBB box = getEntityBoundingBox().grow(pickupRadius, 1, pickupRadius);
        for (EntityItem item : world.getEntitiesWithinAABB(EntityItem.class, box)) {
            if (item.isDead || item.cannotPickup()) continue;
            ItemStack stack = item.getItem();
            ItemStack rest = inventory.add(stack);
            if (rest.getCount() != stack.getCount()) {
                onItemPickup(item, stack.getCount() - rest.getCount());
                if (rest.isEmpty()) item.setDead();
                else item.setItem(rest);
            }
        }
    }

    public void onInventoryChanged() {}

    public void swing() {
        swingArm(EnumHand.MAIN_HAND);
    }

    // --- worker traits (other mods' workers override these, e.g. Necromancy minions) ------------------

    /** Multiplier on mining speed (2 = digs twice as fast). */
    public float digSpeedFactor() {
        return 1.0F;
    }

    /** Gathers through the night instead of resting in the hall. */
    public boolean worksAtNight() {
        return false;
    }

    /** Chance that using a tool actually wears it (0.5 = tools last twice as long). */
    public float toolWearChance() {
        return 1.0F;
    }

    /** Extra fortune levels on every harvested block (may be negative). */
    public int fortuneBonus() {
        return 0;
    }

    /** Runs from zombies and panics when hit (false: stands its ground). */
    public boolean fearsMonsters() {
        return true;
    }

    /** Fights back with whatever it holds when attacked, even without a guard job. */
    public boolean defendsItself() {
        return false;
    }

    /** Guards that hit hard enough without a weapon (undead servants): patrol without waiting for a sword. */
    public boolean fightsBarehanded() {
        return false;
    }

    /** Villagers walk and jump over fields without trampling the farmland (builders make it, farmers tend it). */
    @Override
    public boolean canTrample(World world, net.minecraft.block.Block block, BlockPos pos, float fallDistance) {
        return false;
    }

    /** Takes part in village breeding. */
    public boolean canBreed() {
        return true;
    }

    /** Damages the held tool by one; breaks it like a player would. */
    public void damageTool(int amount) {
        ItemStack held = getHeldItemMainhand();
        if (held.isEmpty() || !held.isItemStackDamageable()) return;
        float wear = toolWearChance();
        if (wear < 1.0F && rand.nextFloat() >= wear) return;
        held.damageItem(amount, this);
        if (held.isEmpty()) setHeldItem(EnumHand.MAIN_HAND, ItemStack.EMPTY);
    }

    /** For a solid target (chest, workbench...) the nearest free cell next to it; otherwise the position itself. */
    public BlockPos standSpot(BlockPos pos) {
        return standSpot(pos, 0);
    }

    /**
     * The {@code attempt}-th best free cell to stand at when working on {@code pos} (nearest first, so the
     * next attempt tries the other side of a chest or tree when the first side cannot be reached).
     */
    public BlockPos standSpot(BlockPos pos, int attempt) {
        boolean solid = world.getBlockState(pos).getMaterial().blocksMovement();
        if (!solid && attempt == 0) return pos;
        List<BlockPos> spots = new ArrayList<>();
        if (!solid) spots.add(pos);
        for (int r = 1; r <= 2; r++) {
            for (BlockPos q : BlockPos.getAllInBoxMutable(pos.add(-r, -2, -r), pos.add(r, 1, r))) {
                int dx = Math.abs(q.getX() - pos.getX()), dz = Math.abs(q.getZ() - pos.getZ());
                if (Math.max(dx, dz) != r) continue;
                if (canStandAt(q)) spots.add(q.toImmutable());
            }
            if (spots.size() > attempt) break;
        }
        if (spots.isEmpty()) return pos;
        spots.sort(java.util.Comparator.comparingDouble(this::getDistanceSqToCenter));
        return spots.get(attempt % spots.size());
    }

    /** Two free blocks over a solid floor that is not a tree top. */
    public boolean canStandAt(BlockPos q) {
        net.minecraft.block.state.IBlockState floor = world.getBlockState(q.down());
        if (!floor.getMaterial().blocksMovement() || floor.getMaterial() == net.minecraft.block.material.Material.LEAVES) return false;
        net.minecraft.block.state.IBlockState feet = world.getBlockState(q), head = world.getBlockState(q.up());
        return !feet.getMaterial().blocksMovement() && !feet.getMaterial().isLiquid()
                && !head.getMaterial().blocksMovement() && !head.getMaterial().isLiquid();
    }

    public boolean moveTo(BlockPos pos, double speed) {
        if (getNavigator().tryMoveToXYZ(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, speed)) return true;
        Vec3d towards = net.minecraft.entity.ai.RandomPositionGenerator.findRandomTargetBlockTowards(this, 12, 6,
                new Vec3d(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
        return towards != null && getNavigator().tryMoveToXYZ(towards.x, towards.y, towards.z, speed);
    }

    public boolean moveTo(Entity e, double speed) {
        return getNavigator().tryMoveToEntityLiving(e, speed) || moveTo(new BlockPos(e), speed);
    }

    /**
     * No player close enough to watch: the only time a worker may skip a way it cannot walk by teleporting
     * (seen teleports look broken; unseen ones just look like it found the way).
     */
    /** /hvdebug watched: every villager acts as if a player were looking (no off-screen shortcuts), for tests. */
    public static boolean debugWatched;

    public boolean unobserved() {
        if (debugWatched) return false;
        return world.getClosestPlayer(posX, posY, posZ, 40.0D, false) == null;
    }

    public boolean isNear(BlockPos pos, double dist) {
        return getDistanceSqToCenter(pos) <= dist * dist;
    }

    // --- combat ---------------------------------------------------------------------------------------

    @Override
    public boolean attackEntityAsMob(Entity target) {
        float dmg = (float) getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).getAttributeValue();
        int knock = 0;
        if (target instanceof EntityLivingBase) {
            dmg += EnchantmentHelper.getModifierForCreature(getHeldItemMainhand(), ((EntityLivingBase) target).getCreatureAttribute());
            knock += EnchantmentHelper.getKnockbackModifier(this);
        }
        swing();
        boolean hit = target.attackEntityFrom(DamageSource.causeMobDamage(this), dmg);
        if (hit) {
            if (knock > 0 && target instanceof EntityLivingBase) {
                ((EntityLivingBase) target).knockBack(this, knock * 0.5F,
                        MathHelper.sin(rotationYaw * 0.017453292F), -MathHelper.cos(rotationYaw * 0.017453292F));
            }
            int fire = EnchantmentHelper.getFireAspectModifier(this);
            if (fire > 0) target.setFire(fire * 4);
            applyEnchantments(this, target);
            damageTool(1);
        }
        return hit;
    }

    @Override
    public boolean attackEntityFrom(DamageSource source, float amount) {
        // lava and fire: the job gets the villager out (seals the lava, uses a water bucket) and may cancel the burn
        if (!world.isRemote && (source.isFireDamage() || source == DamageSource.LAVA) && job != null
                && job.onHazard(source, amount)) {
            return false;
        }
        boolean hurt = super.attackEntityFrom(source, amount);
        if (hurt && !world.isRemote && village != null && source.getTrueSource() instanceof EntityLivingBase
                && !(source.getTrueSource() instanceof EntityPlayer)) {
            village.lastAggressor = (EntityLivingBase) source.getTrueSource();
        }
        return hurt;
    }

    /** Miners climb around their quarry pit; a slip off the staircase hurts like a short drop at most. */
    @Override
    public void fall(float distance, float damageMultiplier) {
        if (!world.isRemote && job != null && job.softLanding()) {
            distance = Math.min(distance, 3.0F);
        }
        // workers off on a job (a miner slipping into a ravine, a lumberjack off a cliff) are hurt but not killed:
        // they climb out by themselves afterwards
        if (!world.isRemote && job != null && getJob() != Profession.VILLAGER && !isChild()) {
            float maxDamage = Math.max(0.0F, getHealth() - 4.0F);
            distance = Math.min(distance, 3.0F + maxDamage / Math.max(0.01F, damageMultiplier));
        }
        super.fall(distance, damageMultiplier);
    }

    @Override
    protected void damageArmor(float damage) {
        damage = Math.max(1.0F, damage / 4.0F);
        for (net.minecraft.inventory.EntityEquipmentSlot slot : VillagerInventory.EQUIPMENT) {
            if (slot.getSlotType() != net.minecraft.inventory.EntityEquipmentSlot.Type.ARMOR) continue;
            ItemStack s = getItemStackFromSlot(slot);
            if (s.getItem() instanceof net.minecraft.item.ItemArmor) s.damageItem((int) damage, this);
        }
    }

    @Override
    public void onDeath(DamageSource cause) {
        if (!world.isRemote) {
            if (craftTask != null) craftTask.abort();
            // orders placed with this villager go back to the village: another one that knows the recipe may take them
            if (village != null) {
                for (com.electrifiedded.helpfulvillagers.craft.CraftOrder o : village.queue) {
                    if (getUniqueID().equals(o.assignee)) o.assignee = null;
                }
            }
            if (job != null) job.stop();
            inventory.dropAll();
            ITextComponent msg = getCombatTracker().getDeathMessage();
            Messages.broadcast(world, getPosition(), Messages.Kind.DEATH, msg);
        }
        super.onDeath(cause);
    }

    // --- interaction ----------------------------------------------------------------------------------

    @Override
    public boolean processInteract(EntityPlayer player, EnumHand hand) {
        ItemStack held = player.getHeldItem(hand);
        if (held.getItem() == Items.NAME_TAG || held.getItem() == Items.SPAWN_EGG || held.getItem() == Items.LEAD) return false;
        if (player.isSneaking() || hand != EnumHand.MAIN_HAND || !isEntityAlive()) return false;
        if (world.isRemote) return true;
        EntityHelpfulVillager guard = GuardAssignments.take(player);
        if (guard != null) {
            if (guard != this && guard.isEntityAlive()) {
                guard.setLeader(this);
                player.sendMessage(new TextComponentTranslation("helpfulvillagers.msg.guarding", guard.getDisplayName(), getDisplayName()));
                return true;
            }
            player.sendMessage(new TextComponentTranslation("helpfulvillagers.msg.guard_cancelled"));
        }
        if (isChild()) return true;
        getNavigator().clearPath();
        Net.openDialog((EntityPlayerMP) player, this);
        return true;
    }

    @Override
    public ITextComponent getDisplayName() {
        TextComponentTranslation job = new TextComponentTranslation(getJob().translationKey());
        if (hasCustomName()) {
            TextComponentTranslation t = new TextComponentTranslation("helpfulvillagers.name.named", getCustomNameTag(), job);
            t.getStyle().setHoverEvent(getHoverEvent());
            return t;
        }
        return job;
    }

    @Override
    public EntityVillager createChild(EntityAgeable mate) {
        EntityHelpfulVillager child = new EntityHelpfulVillager(world);
        child.onInitialSpawn(world.getDifficultyForLocation(new BlockPos(child)), null);
        return child;
    }

    @Override
    protected boolean canDespawn() {
        return false;
    }

    // --- persistence ----------------------------------------------------------------------------------

    @Override
    public void writeEntityToNBT(NBTTagCompound tag) {
        super.writeEntityToNBT(tag);
        tag.setInteger("HVJob", getJob().ordinal());
        tag.setTag("HVInventory", inventory.write());
        NBTTagList t = new NBTTagList();
        for (ItemStack s : taught) t.appendTag(s.writeToNBT(new NBTTagCompound()));
        tag.setTag("HVTaught", t);
        NBTTagList fg = new NBTTagList();
        for (ItemStack s : forgotten) fg.appendTag(s.writeToNBT(new NBTTagCompound()));
        tag.setTag("HVForgotten", fg);
        if (savedHallDoor != null) tag.setTag("HVHall", NBTUtil.createPosTag(savedHallDoor));
        if (savedVillage != null) tag.setTag("HVVillage", NBTUtil.createPosTag(savedVillage));
        if (leaderId != null) tag.setUniqueId("HVLeader", leaderId);
        if (job != null) tag.setTag("HVJobData", job.write());
        else if (pendingJobData != null) tag.setTag("HVJobData", pendingJobData);
        if (craftTask != null) tag.setTag("HVCraft", craftTask.write());
        else if (pendingCraftData != null) tag.setTag("HVCraft", pendingCraftData);
    }

    @Override
    public void readEntityFromNBT(NBTTagCompound tag) {
        super.readEntityFromNBT(tag);
        dataManager.set(JOB, Profession.byId(tag.getInteger("HVJob")).ordinal());
        inventory.read(tag.getTagList("HVInventory", Constants.NBT.TAG_COMPOUND));
        taught.clear();
        NBTTagList t = tag.getTagList("HVTaught", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < t.tagCount(); i++) {
            ItemStack s = new ItemStack(t.getCompoundTagAt(i));
            if (!s.isEmpty()) taught.add(s);
        }
        forgotten.clear();
        NBTTagList fg = tag.getTagList("HVForgotten", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < fg.tagCount(); i++) {
            ItemStack s = new ItemStack(fg.getCompoundTagAt(i));
            if (!s.isEmpty()) forgotten.add(s);
        }
        savedHallDoor = tag.hasKey("HVHall") ? NBTUtil.getPosFromTag(tag.getCompoundTag("HVHall")) : null;
        savedVillage = tag.hasKey("HVVillage") ? NBTUtil.getPosFromTag(tag.getCompoundTag("HVVillage")) : null;
        leaderId = tag.hasUniqueId("HVLeader") ? tag.getUniqueId("HVLeader") : null;
        pendingJobData = tag.hasKey("HVJobData") ? tag.getCompoundTag("HVJobData") : null;
        pendingCraftData = tag.hasKey("HVCraft") ? tag.getCompoundTag("HVCraft") : null;
        job = null;
        setCanPickUpLoot(false);
    }

    /** Copies age and position from a vanilla villager this one replaces. */
    public void copyFromVanilla(EntityVillager v) {
        setLocationAndAngles(v.posX, v.posY, v.posZ, v.rotationYaw, v.rotationPitch);
        setGrowingAge(v.getGrowingAge());
        if (v.hasCustomName()) setCustomNameTag(v.getCustomNameTag());
        HelpfulVillagers.LOG.debug("Replaced vanilla villager {} at {}", v.getEntityId(), v.getPosition());
    }
}
