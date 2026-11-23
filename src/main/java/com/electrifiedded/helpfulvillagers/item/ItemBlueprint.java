package com.electrifiedded.helpfulvillagers.item;

import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.build.BlueprintStore;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.client.resources.I18n;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Builder's blueprint. Empty: right-click two blocks to mark opposite corners of a building (like the area of a
 * structure block, at most 32 per side), then sneak + right-click to copy it. The copy is saved as a vanilla
 * structure file in the world's {@code structures} folder, so it also shows up in every builder's marker list
 * and loads in a structure block. Filled: right-click a builder's marker to have that building built there.
 * Rename the blueprint in an anvil before copying to give the building a name.
 */
public class ItemBlueprint extends Item {

    public static final int MAX_SIZE = 32;

    public ItemBlueprint() {
        setRegistryName(HelpfulVillagers.MODID, "blueprint");
        setTranslationKey(HelpfulVillagers.MODID + ".blueprint");
        setCreativeTab(CreativeTabs.TOOLS);
        setMaxStackSize(16);
        addPropertyOverride(new net.minecraft.util.ResourceLocation(HelpfulVillagers.MODID, "filled"),
                (stack, world, entity) -> blueprintId(stack) != null ? 1.0F : 0.0F);
    }

    /** Id of the building a filled blueprint holds, or null. */
    @Nullable
    public static String blueprintId(ItemStack s) {
        if (s.isEmpty() || !(s.getItem() instanceof ItemBlueprint) || !s.hasTagCompound()) return null;
        String id = s.getTagCompound().getString("Blueprint");
        return id.isEmpty() ? null : id;
    }

    @Nullable
    public static BlockPos corner(ItemStack s, String key) {
        if (!s.hasTagCompound() || !s.getTagCompound().hasKey(key)) return null;
        return BlockPos.fromLong(s.getTagCompound().getLong(key));
    }

    @Override
    public boolean hasEffect(ItemStack stack) {
        return blueprintId(stack) != null;
    }

    @Override
    public int getItemStackLimit(ItemStack stack) {
        return blueprintId(stack) != null || stack.hasTagCompound() ? 1 : 16;
    }

    @Override
    public EnumActionResult onItemUse(EntityPlayer player, World world, BlockPos pos, EnumHand hand, EnumFacing facing,
                                      float hitX, float hitY, float hitZ) {
        ItemStack stack = player.getHeldItem(hand);
        if (blueprintId(stack) != null) return EnumActionResult.PASS;
        if (player.isSneaking()) {
            if (!world.isRemote) capture(player, world, stack);
            return EnumActionResult.SUCCESS;
        }
        if (world.isRemote) return EnumActionResult.SUCCESS;
        if (stack.getCount() > 1) {
            // marking splits one blueprint off the stack
            ItemStack one = stack.splitStack(1);
            if (!player.inventory.addItemStackToInventory(one)) player.dropItem(one, false);
            stack = one;
        }
        NBTTagCompound t = stack.hasTagCompound() ? stack.getTagCompound() : new NBTTagCompound();
        BlockPos a = corner(stack, "A"), b = corner(stack, "B");
        if (a == null || b != null) {
            t.setLong("A", pos.toLong());
            t.removeTag("B");
            stack.setTagCompound(t);
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_a", pos.getX(), pos.getY(), pos.getZ()), true);
        } else {
            t.setLong("B", pos.toLong());
            stack.setTagCompound(t);
            BlockPos size = sizeOf(a, pos);
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_b",
                    size.getX(), size.getY(), size.getZ()), true);
        }
        return EnumActionResult.SUCCESS;
    }

    @Override
    public ActionResult<ItemStack> onItemRightClick(World world, EntityPlayer player, EnumHand hand) {
        ItemStack stack = player.getHeldItem(hand);
        if (blueprintId(stack) == null && player.isSneaking()) {
            if (!world.isRemote) capture(player, world, stack);
            return new ActionResult<>(EnumActionResult.SUCCESS, stack);
        }
        return new ActionResult<>(EnumActionResult.PASS, stack);
    }

    public static BlockPos sizeOf(BlockPos a, BlockPos b) {
        return new BlockPos(Math.abs(a.getX() - b.getX()) + 1, Math.abs(a.getY() - b.getY()) + 1, Math.abs(a.getZ() - b.getZ()) + 1);
    }

    private void capture(EntityPlayer player, World world, ItemStack stack) {
        BlockPos a = corner(stack, "A"), b = corner(stack, "B");
        if (a == null || b == null) {
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_corners"), true);
            return;
        }
        BlockPos size = sizeOf(a, b);
        if (size.getX() > MAX_SIZE || size.getY() > MAX_SIZE || size.getZ() > MAX_SIZE) {
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_big", MAX_SIZE), true);
            return;
        }
        BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        if (!world.isAreaLoaded(min, min.add(size))) return;
        // the entrance faces where the player stands; layers under the player's feet count as underground
        double cx = min.getX() + size.getX() / 2.0, cz = min.getZ() + size.getZ() / 2.0;
        EnumFacing front = EnumFacing.getFacingFromVector((float) (player.posX - cx), 0, (float) (player.posZ - cz));
        if (front.getAxis() == EnumFacing.Axis.Y) front = player.getHorizontalFacing().getOpposite();
        int ground = Math.max(0, Math.min(size.getY() - 1, (int) Math.floor(player.posY) - min.getY()));
        String name = stack.hasDisplayName() ? stack.getDisplayName() : defaultName(world);
        Blueprint bp = Blueprint.capture(world, min, size, front, ground, "hvname:" + name);
        if (bp.countNonAir() == 0) {
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_empty"), true);
            return;
        }
        String id = BlueprintStore.save(world, bp, stack.hasDisplayName() ? stack.getDisplayName() : "building");
        if (id == null) {
            player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_failed"), true);
            return;
        }
        ItemStack filled = stack.getCount() > 1 ? stack.splitStack(1) : stack;
        NBTTagCompound t = new NBTTagCompound();
        t.setString("Blueprint", id);
        t.setString("BpName", name);
        t.setString("BpSize", size.getX() + "x" + size.getY() + "x" + size.getZ());
        t.setInteger("BpBlocks", bp.countNonAir());
        if (filled.hasTagCompound() && filled.getTagCompound().hasKey("display")) t.setTag("display", filled.getTagCompound().getTag("display"));
        filled.setTagCompound(t);
        if (filled != stack && !player.inventory.addItemStackToInventory(filled)) player.dropItem(filled, false);
        player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.blueprint_saved", name, size.getX(), size.getY(), size.getZ()), false);
    }

    private static String defaultName(World world) {
        java.io.File[] f = BlueprintStore.folder(world).listFiles((d, n) -> n.startsWith("hv_"));
        return "#" + ((f == null ? 0 : f.length) + 1);
    }

    @Override
    @SideOnly(Side.CLIENT)
    public void addInformation(ItemStack stack, @Nullable World world, List<String> tooltip, ITooltipFlag flag) {
        if (blueprintId(stack) != null) {
            NBTTagCompound t = stack.getTagCompound();
            tooltip.add(I18n.format("tooltip.helpfulvillagers.blueprint_filled", t.getString("BpName"), t.getString("BpSize"), t.getInteger("BpBlocks")));
            tooltip.add(I18n.format("tooltip.helpfulvillagers.blueprint_use"));
            return;
        }
        BlockPos a = corner(stack, "A"), b = corner(stack, "B");
        if (a != null && b != null) {
            BlockPos s = sizeOf(a, b);
            tooltip.add(I18n.format("tooltip.helpfulvillagers.blueprint_area", s.getX(), s.getY(), s.getZ()));
        }
        tooltip.add(I18n.format("tooltip.helpfulvillagers.blueprint_empty1"));
        tooltip.add(I18n.format("tooltip.helpfulvillagers.blueprint_empty2"));
    }
}
