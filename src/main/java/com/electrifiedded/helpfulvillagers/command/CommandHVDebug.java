package com.electrifiedded.helpfulvillagers.command;

import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.village.GuildHall;
import com.electrifiedded.helpfulvillagers.village.VillageRecord;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;

/** /hvdebug — prints what every helpful villager knows about its village, hall and task (operators only). */
public class CommandHVDebug extends CommandBase {

    @Override
    public String getName() {
        return "hvdebug";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/hvdebug";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) {
        // RCON runs commands on its own thread: do the work on the server thread and wait for it
        try {
            String out = server.callFromMainThread(() -> report(server, args)).get();
            sender.sendMessage(new TextComponentString(out));
        } catch (Exception e) {
            sender.sendMessage(new TextComponentString("hvdebug failed: " + e));
        }
    }

    private static net.minecraft.item.ItemStack parseStack(String spec, int count) {
        int meta = 0;
        int at = spec.lastIndexOf('@');
        if (at > 0) {
            meta = Integer.parseInt(spec.substring(at + 1));
            spec = spec.substring(0, at);
        }
        net.minecraft.item.Item item = net.minecraft.item.Item.getByNameOrId(spec);
        return item == null ? net.minecraft.item.ItemStack.EMPTY : new net.minecraft.item.ItemStack(item, count, meta);
    }

    private static String invSummary(EntityHelpfulVillager v) {
        StringBuilder sb = new StringBuilder("[");
        int used = 0;
        for (int i = 0; i < com.electrifiedded.helpfulvillagers.entity.VillagerInventory.MAIN; i++) {
            net.minecraft.item.ItemStack s = v.inventory.getStackInSlot(i);
            if (s.isEmpty()) continue;
            used++;
            if (used <= 6) sb.append(s.getItem().getRegistryName().getPath()).append('x').append(s.getCount()).append(',');
        }
        return sb.append(used).append(" slots]").toString();
    }

    private static String report(MinecraftServer server, String[] args) {
        StringBuilder all = new StringBuilder();
        if (args.length > 0 && args[0].equals("keepalive")) {
            // dedicated servers stop ticking entities 300 ticks after the last player left; tests need them running
            for (net.minecraft.world.WorldServer w : server.worlds) w.resetUpdateEntityTick();
            return "ok";
        }
        if (args.length >= 2 && args[0].equals("watched")) {
            // /hvdebug watched on|off -> villagers behave as if a player were near (no teleports)
            com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager.debugWatched = args[1].equals("on");
            return "watched=" + com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager.debugWatched;
        }
        if (args.length >= 5 && args[0].equals("minesite")) {
            // /hvdebug minesite <id> <x> <y> <z> [under] -> the miner's own shaft starts there (regression tests)
            net.minecraft.entity.Entity e = server.getWorld(0).getEntityByID(Integer.parseInt(args[1]));
            if (!(e instanceof com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager)) return "no villager";
            com.electrifiedded.helpfulvillagers.ai.job.Job j = ((com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager) e).job();
            if (!(j instanceof com.electrifiedded.helpfulvillagers.ai.job.MinerJob)) return "not a miner";
            ((com.electrifiedded.helpfulvillagers.ai.job.MinerJob) j).forceSite(new net.minecraft.util.math.BlockPos(Integer.parseInt(args[2]),
                    Integer.parseInt(args[3]), Integer.parseInt(args[4])), args.length > 5 && args[5].equals("under"));
            return "ok";
        }
        if (args.length >= 2 && args[0].equals("state")) {
            // /hvdebug state <id> -> one machine-readable line (regression tests)
            net.minecraft.entity.Entity e = server.getWorld(0).getEntityByID(Integer.parseInt(args[1]));
            if (!(e instanceof com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager)) return "no villager";
            com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager v = (com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager) e;
            com.electrifiedded.helpfulvillagers.ai.job.Job j = v.job();
            return "pos=" + (int) Math.floor(v.posX) + "," + (int) Math.floor(v.posY) + "," + (int) Math.floor(v.posZ)
                    + " prof=" + v.getJob() + " hp=" + (int) v.getHealth()
                    + (j instanceof com.electrifiedded.helpfulvillagers.ai.job.MinerJob ? " " + ((com.electrifiedded.helpfulvillagers.ai.job.MinerJob) j).testState() : "")
                    + " | " + (j == null ? "" : j.status + " || " + j.moveDebugPublic());
        }
        if (args.length > 0 && args[0].equals("quarry")) {
            // /hvdebug quarry -> every loaded marker torch with its layer, tasks and miners
            for (net.minecraft.world.WorldServer w : server.worlds) {
                for (net.minecraft.util.math.BlockPos p : com.electrifiedded.helpfulvillagers.quarry.QuarrySites.in(w)) {
                    net.minecraft.tileentity.TileEntity te = w.getTileEntity(p);
                    if (te instanceof com.electrifiedded.helpfulvillagers.block.TileQuarryMarker) {
                        all.append(((com.electrifiedded.helpfulvillagers.block.TileQuarryMarker) te).debug()).append('\n');
                    }
                }
            }
            return all.length() == 0 ? "no marker torches loaded" : all.toString();
        }
        if (args.length >= 2 && args[0].equals("run")) {
            // /hvdebug run <command...> -> a vanilla command on the server thread (RCON runs on its own thread)
            String cmd = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
            int r = server.getCommandManager().executeCommand(server, cmd);
            return "ran (" + r + "): " + cmd;
        }
        if (args.length >= 4 && args[0].equals("exportvillage")) {
            // /hvdebug exportvillage <x> <y> <z> -> vanilla village buildings as templates in <world>/hv_export (dev)
            return VillageExport.export(server.getWorld(0), new net.minecraft.util.math.BlockPos(Integer.parseInt(args[1]),
                    Integer.parseInt(args[2]), Integer.parseInt(args[3])));
        }
        if (args.length > 0 && args[0].equals("build")) {
            // /hvdebug build -> every loaded builder's marker: blueprint, placement, phase, progress, needs
            for (net.minecraft.world.WorldServer w : server.worlds) {
                for (net.minecraft.util.math.BlockPos p : com.electrifiedded.helpfulvillagers.build.BuildSites.in(w)) {
                    net.minecraft.tileentity.TileEntity te = w.getTileEntity(p);
                    if (te instanceof com.electrifiedded.helpfulvillagers.block.TileBuildMarker) {
                        all.append(((com.electrifiedded.helpfulvillagers.block.TileBuildMarker) te).debug()).append("\n");
                    }
                }
            }
            return all.length() == 0 ? "no builder's markers loaded" : all.toString();
        }
        if (args.length >= 6 && args[0].equals("buildsite")) {
            // /hvdebug buildsite <x> <y> <z> <facing> <blueprint id> -> puts a builder's marker there (tests)
            net.minecraft.util.math.BlockPos pos = new net.minecraft.util.math.BlockPos(Integer.parseInt(args[1]),
                    Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            World w = server.getWorld(0);
            net.minecraft.util.EnumFacing f = net.minecraft.util.EnumFacing.byName(args[4]);
            if (f == null || f.getAxis() == net.minecraft.util.EnumFacing.Axis.Y) return "bad facing";
            w.setBlockState(pos, com.electrifiedded.helpfulvillagers.block.ModBlocks.BUILD_MARKER.getDefaultState()
                    .withProperty(com.electrifiedded.helpfulvillagers.block.BlockBuildMarker.FACING, f));
            net.minecraft.tileentity.TileEntity te = w.getTileEntity(pos);
            if (!(te instanceof com.electrifiedded.helpfulvillagers.block.TileBuildMarker)) return "no tile";
            com.electrifiedded.helpfulvillagers.block.TileBuildMarker m = (com.electrifiedded.helpfulvillagers.block.TileBuildMarker) te;
            m.applyField(com.electrifiedded.helpfulvillagers.block.TileBuildMarker.F_SELECT, 0, args[5], null);
            if (args.length >= 7) m.applyField(com.electrifiedded.helpfulvillagers.block.TileBuildMarker.F_LENGTH, Integer.parseInt(args[6]), "", null);
            return "marker " + m.debug();
        }
        if (args.length >= 2 && args[0].equals("buildfield")) {
            // /hvdebug buildfield <x> <y> <z> <field> <value> -> change a setting of a builder's marker
            net.minecraft.util.math.BlockPos pos = new net.minecraft.util.math.BlockPos(Integer.parseInt(args[1]),
                    Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            net.minecraft.tileentity.TileEntity te = server.getWorld(0).getTileEntity(pos);
            if (!(te instanceof com.electrifiedded.helpfulvillagers.block.TileBuildMarker)) return "no marker";
            ((com.electrifiedded.helpfulvillagers.block.TileBuildMarker) te).applyField(Integer.parseInt(args[4]), Integer.parseInt(args[5]), "", null);
            return ((com.electrifiedded.helpfulvillagers.block.TileBuildMarker) te).debug();
        }
        if (args.length > 0 && args[0].equals("reloadrecipes")) {
            java.util.List<String> problems = com.electrifiedded.helpfulvillagers.craft.RecipeLists.reload();
            problems.addAll(com.electrifiedded.helpfulvillagers.village.StorageRules.reload());
            for (World w : server.worlds) com.electrifiedded.helpfulvillagers.village.VillageManager.get(w).requestScanAll();
            return problems.isEmpty() ? "recipe lists reloaded" : "recipe lists reloaded, problems: " + String.join("; ", problems);
        }
        if (args.length >= 4 && args[0].equals("storage")) {
            // /hvdebug storage <x> <y> <z> -> is that block a villager storage, what does it hold
            net.minecraft.util.math.BlockPos pos = new net.minecraft.util.math.BlockPos(Integer.parseInt(args[1]),
                    Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            World w = server.getWorld(0);
            net.minecraft.tileentity.TileEntity te = w.getTileEntity(pos);
            net.minecraftforge.items.IItemHandler h = com.electrifiedded.archaiclib.storage.StorageAccess.handler(te);
            return w.getBlockState(pos).getBlock().getRegistryName() + " te=" + (te == null ? "none" : te.getClass().getSimpleName())
                    + " storage=" + com.electrifiedded.archaiclib.storage.StorageAccess.isStorage(te)
                    + (h == null ? " no inventory" : " slots=" + h.getSlots() + " free=" + com.electrifiedded.archaiclib.storage.StorageAccess.freeSlots(h)
                    + " items=" + com.electrifiedded.archaiclib.storage.StorageAccess.contents(h));
        }
        if (args.length >= 3 && args[0].equals("plan")) {
            // /hvdebug plan <item[@meta]> <count> -> what the village would collect and craft (dry run)
            net.minecraft.item.ItemStack want = parseStack(args[1], Integer.parseInt(args[2]));
            if (want.isEmpty()) return "unknown item";
            for (World world : server.worlds) {
                for (Entity e : world.loadedEntityList) {
                    if (!(e instanceof EntityHelpfulVillager) || ((EntityHelpfulVillager) e).village() == null) continue;
                    VillageRecord vr = ((EntityHelpfulVillager) e).village();
                    com.electrifiedded.helpfulvillagers.craft.CraftPlan plan = com.electrifiedded.helpfulvillagers.craft.CraftPlanner.plan(want, want.getCount(), vr.stockSnapshot(world));
                    StringBuilder sb = new StringBuilder(plan.ok() ? "OK" : "MISSING " + plan.missing);
                    for (com.electrifiedded.helpfulvillagers.craft.CraftPlan.Material m : plan.materials) sb.append(" | take ").append(m.amount).append('x').append(m.display.getDisplayName());
                    for (com.electrifiedded.helpfulvillagers.craft.CraftPlan.Step st : plan.steps) sb.append(" | ").append(st.isSmelting() ? "smelt " : "craft ").append(st.times).append("x -> ").append(st.output().getDisplayName());
                    return sb.toString();
                }
            }
            return "no village";
        }
        if (args.length >= 4 && args[0].equals("order")) {
            // /hvdebug order <item[@meta]> <count> <profession>  -> villager order for testing the craft chain
            net.minecraft.item.ItemStack wanted = parseStack(args[1], Integer.parseInt(args[2]));
            net.minecraft.item.Item item = wanted.isEmpty() ? null : wanted.getItem();
            com.electrifiedded.helpfulvillagers.entity.Profession prof = com.electrifiedded.helpfulvillagers.entity.Profession.valueOf(args[3].toUpperCase(java.util.Locale.ROOT));
            for (World world : server.worlds) {
                for (Entity e : world.loadedEntityList) {
                    if (e instanceof EntityHelpfulVillager && ((EntityHelpfulVillager) e).village() != null && item != null) {
                        com.electrifiedded.helpfulvillagers.craft.CraftOrder o = new com.electrifiedded.helpfulvillagers.craft.CraftOrder(
                                wanted, "debug", args.length >= 5 ? java.util.UUID.randomUUID() : null, prof);
                        if (args.length >= 5) {
                            // /hvdebug order <item> <n> <prof> <villagerId> -> a player-style order placed with that villager
                            Entity a = world.getEntityByID(Integer.parseInt(args[4]));
                            if (!(a instanceof EntityHelpfulVillager)) return "no such villager";
                            o.assignTo(a.getUniqueID());
                        }
                        ((EntityHelpfulVillager) e).village().addOrder(o);
                        return "queued";
                    }
                }
            }
            return "no village";
        }
        if (args.length >= 2 && args[0].equals("recipes")) {
            // /hvdebug recipes <item[@meta]> -> crafting recipes making it: output NBT and ingredient options
            net.minecraft.item.ItemStack want = parseStack(args[1], 1);
            StringBuilder sb = new StringBuilder();
            for (net.minecraft.item.crafting.IRecipe r : net.minecraftforge.fml.common.registry.ForgeRegistries.RECIPES) {
                net.minecraft.item.ItemStack o = r.getRecipeOutput();
                if (o.getItem() != want.getItem() || (want.getHasSubtypes() && o.getMetadata() != want.getMetadata())) continue;
                sb.append(r.getRegistryName()).append(" -> ").append(o.getTagCompound()).append(" in:");
                for (net.minecraft.item.crafting.Ingredient ing : r.getIngredients()) {
                    net.minecraft.item.ItemStack[] m = ing.getMatchingStacks();
                    if (m.length > 0) sb.append(' ').append(m[0].getItem().getRegistryName()).append('@').append(m[0].getMetadata()).append(m[0].getTagCompound() == null ? "" : m[0].getTagCompound().toString());
                }
                sb.append(" | ");
            }
            return sb.length() == 0 ? "none" : sb.toString();
        }
        if (args.length >= 3 && args[0].equals("teach")) {
            // /hvdebug teach <entityId> <item[@meta]> -> same as the Teach screen
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (!(e instanceof EntityHelpfulVillager)) continue;
                net.minecraft.item.ItemStack s = parseStack(args[2], 1);
                if (s.isEmpty()) return "unknown item";
                return ((EntityHelpfulVillager) e).learn(s) ? "learned" : "already known";
            }
            return "no such villager";
        }
        if (args.length > 0 && args[0].equals("halls")) {
            // /hvdebug halls -> every hall each villager's village knows, and the jobs it unlocks
            java.util.Set<VillageRecord> seen = new java.util.HashSet<>();
            for (World world : server.worlds) {
                for (Entity e : world.loadedEntityList) {
                    if (!(e instanceof EntityHelpfulVillager)) continue;
                    VillageRecord rec = ((EntityHelpfulVillager) e).village();
                    if (rec == null || !seen.add(rec)) continue;
                    all.append("village ").append(rec.center).append(" unlocked=").append(rec.unlocked()).append(':');
                    for (GuildHall h : rec.halls()) {
                        all.append(" [").append(h.profession.name).append(" door=").append(h.door)
                                .append(" stand=").append(h.inside.size()).append(" chests=").append(h.chests).append(']');
                    }
                    all.append(" | ");
                }
            }
            all.append("rejected: ").append(com.electrifiedded.helpfulvillagers.village.HallScanner.lastRejects);
            return all.toString();
        }
        if (args.length >= 3 && args[0].equals("give")) {
            // /hvdebug give <entityId> <item[@meta]> [n] -> into the villager's bag; /hvdebug give <id> clear -> empty bag
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (!(e instanceof EntityHelpfulVillager)) continue;
                EntityHelpfulVillager v = (EntityHelpfulVillager) e;
                if (args[2].equals("clear")) {
                    for (int i = 0; i < com.electrifiedded.helpfulvillagers.entity.VillagerInventory.MAIN; i++) {
                        v.inventory.setInventorySlotContents(i, net.minecraft.item.ItemStack.EMPTY);
                    }
                    return "bag cleared";
                }
                net.minecraft.item.ItemStack s = parseStack(args[2], args.length >= 4 ? Integer.parseInt(args[3]) : 1);
                if (s.isEmpty()) return "unknown item";
                v.inventory.addOrDrop(s);
                return "gave " + s + " -> " + invSummary(v);
            }
            return "no such villager";
        }
        if (args.length >= 5 && args[0].equals("path")) {
            // /hvdebug path <entityId> <x> <y> <z> -> one full path search right now, printed (dev)
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (!(e instanceof com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager)) continue;
                net.minecraft.util.math.BlockPos to = new net.minecraft.util.math.BlockPos(Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
                com.electrifiedded.helpfulvillagers.ai.job.Job j = ((com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager) e).job();
                return args.length >= 6 ? j.probeCells(to) : j.probePath(to);
            }
            return "no such villager";
        }
        if (args.length >= 5 && args[0].equals("walk")) {
            // /hvdebug walk <entityId> <x> <y> <z> -> walks there with the path search (dev)
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (!(e instanceof com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager)) continue;
                net.minecraft.util.math.BlockPos to = new net.minecraft.util.math.BlockPos(Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
                ((com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager) e).debugWalk = to;
                return "walking to " + to;
            }
            return "no such villager";
        }
        if (args.length >= 3 && args[0].equals("tp")) {
            // /hvdebug tp <entityId> <x> <z> -> onto the top block there
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (e == null) continue;
                // /hvdebug tp <entityId> <x> <y> <z> -> exactly there (inside halls of the sky test platform)
                net.minecraft.util.math.BlockPos top = args.length >= 5
                        ? new net.minecraft.util.math.BlockPos(Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]))
                        : world.getTopSolidOrLiquidBlock(new net.minecraft.util.math.BlockPos(Integer.parseInt(args[2]), 0, Integer.parseInt(args[3])));
                ((net.minecraft.entity.EntityLivingBase) e).setPositionAndUpdate(top.getX() + 0.5, top.getY(), top.getZ() + 0.5);
                return "at " + top;
            }
            return "no such entity";
        }
        if (args.length >= 3 && args[0].equals("job")) {
            // /hvdebug job <entityId> <profession> -> same check as the profession GUI
            for (World world : server.worlds) {
                Entity e = world.getEntityByID(Integer.parseInt(args[1]));
                if (!(e instanceof EntityHelpfulVillager)) continue;
                EntityHelpfulVillager v = (EntityHelpfulVillager) e;
                com.electrifiedded.helpfulvillagers.entity.Profession p = com.electrifiedded.helpfulvillagers.entity.Profession.valueOf(args[2].toUpperCase(java.util.Locale.ROOT));
                if (p != com.electrifiedded.helpfulvillagers.entity.Profession.VILLAGER && (v.village() == null || !v.village().unlocked().contains(p))) return "locked";
                v.setJob(p);
                return "ok " + p.name;
            }
            return "no such villager";
        }
        for (World world : server.worlds) {
            java.util.Set<VillageRecord> seen = new java.util.HashSet<>();
            for (Entity e : world.loadedEntityList) {
                if (!(e instanceof EntityHelpfulVillager)) continue;
                EntityHelpfulVillager v = (EntityHelpfulVillager) e;
                VillageRecord rec = v.village();
                GuildHall hall = v.hall();
                StringBuilder sb = new StringBuilder();
                sb.append('#').append(v.getEntityId()).append(' ').append(v.getJob().name)
                        .append(" @").append(v.getPosition().toString())
                        .append(" tool=").append(v.hasTool())
                        .append(" village=").append(rec == null ? "none" : rec.center + " r" + rec.radius + " halls=" + rec.halls().size())
                        .append(" hall=").append(hall == null ? "none" : hall.door + " chests=" + hall.chests.size() + " inside=" + hall.inside.size())
                        .append(" leader=").append(v.hasLeader())
                        .append(" status=").append(v.job().status).append(v.job() instanceof com.electrifiedded.helpfulvillagers.ai.job.BuilderJob ? " " + ((com.electrifiedded.helpfulvillagers.ai.job.BuilderJob) v.job()).debugLine() : "").append(" nav=").append(!v.getNavigator().noPath())
                        .append(" day=").append(world.isDaytime())
                        .append(" target=").append(v.getAttackTarget() == null ? "-" : v.getAttackTarget().getName() + (v.getAttackTarget().isEntityAlive() ? "" : "(dead)"))
                        .append(" craft=").append(v.craftTask != null)
                        .append(" ai=").append(runningTasks(v))
                        .append(" inv=").append(invSummary(v))
                        .append(" vanillaVillages=").append(world.getVillageCollection().getVillageList().size());
                all.append(sb).append(" | ");
                if (rec != null && seen.add(rec)) {
                    all.append("QUEUE:");
                    for (com.electrifiedded.helpfulvillagers.craft.CraftOrder o : rec.queue) {
                        all.append(' ').append(o.item.getItem().getRegistryName()).append('x').append(o.item.getCount())
                                .append(o.missing.isEmpty() ? "" : " missing" + o.missing);
                    }
                    all.append(" ACTIVE:");
                    for (com.electrifiedded.helpfulvillagers.craft.CraftOrder o : rec.active) {
                        all.append(' ').append(o.item.getItem().getRegistryName()).append(" for=").append(o.forProfession)
                                .append(" by=").append(o.requesterName).append(" to=").append(o.assignee);
                    }
                    all.append(" eco=").append(rec.economy.isReady()).append(" | ");
                }
            }
        }
        return all.toString();
    }

    /** Simple names of the AI tasks running now. */
    private static String runningTasks(net.minecraft.entity.EntityLiving e) {
        StringBuilder sb = new StringBuilder();
        for (net.minecraft.entity.ai.EntityAITasks.EntityAITaskEntry t : e.tasks.taskEntries) {
            if (!t.using) continue;
            String n = t.action.getClass().getSimpleName();
            if (n.isEmpty()) n = t.action.getClass().getName().replaceAll(".*\\.", "");
            sb.append(sb.length() == 0 ? "" : ",").append(n);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
