package com.electrifiedded.helpfulvillagers.block;

import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyDirection;
import net.minecraft.block.state.BlockFaceShape;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.Random;

/**
 * Builder's marker: a stake with a blue flag. The building goes right in front of it, the way the player looked
 * when placing it, entrance toward the stake. Right-click opens the settings (what to build, turn, shift, path);
 * right-click with a filled blueprint puts that blueprint in.
 */
public class BlockBuildMarker extends Block {

    public static final PropertyDirection FACING = PropertyDirection.create("facing", EnumFacing.Plane.HORIZONTAL);
    private static final AxisAlignedBB TORCH_AABB = new AxisAlignedBB(0.4D, 0.0D, 0.4D, 0.6D, 0.6D, 0.6D);

    public BlockBuildMarker() {
        super(Material.CIRCUITS);
        setRegistryName(HelpfulVillagers.MODID, "builder_marker");
        setTranslationKey(HelpfulVillagers.MODID + ".builder_marker");
        setCreativeTab(CreativeTabs.TOOLS);
        setHardness(0.0F);
        setSoundType(SoundType.WOOD);
        setDefaultState(blockState.getBaseState().withProperty(FACING, EnumFacing.NORTH));
    }

    // --- shape: a torch ---------------------------------------------------------------------------------

    @Override
    public AxisAlignedBB getBoundingBox(IBlockState state, IBlockAccess source, BlockPos pos) {
        return TORCH_AABB;
    }

    @Override
    public AxisAlignedBB getCollisionBoundingBox(IBlockState state, IBlockAccess world, BlockPos pos) {
        return NULL_AABB;
    }

    @Override
    public boolean isOpaqueCube(IBlockState state) {
        return false;
    }

    @Override
    public boolean isFullCube(IBlockState state) {
        return false;
    }

    @Override
    public BlockFaceShape getBlockFaceShape(IBlockAccess world, IBlockState state, BlockPos pos, EnumFacing face) {
        return BlockFaceShape.UNDEFINED;
    }

    @Override
    @SideOnly(Side.CLIENT)
    public BlockRenderLayer getRenderLayer() {
        return BlockRenderLayer.CUTOUT;
    }

    private static boolean canStandOn(World world, BlockPos below) {
        IBlockState s = world.getBlockState(below);
        return s.isSideSolid(world, below, EnumFacing.UP) || s.getBlock().canPlaceTorchOnTop(s, world, below);
    }

    @Override
    public boolean canPlaceBlockAt(World world, BlockPos pos) {
        return super.canPlaceBlockAt(world, pos) && canStandOn(world, pos.down());
    }

    @Override
    public void neighborChanged(IBlockState state, World world, BlockPos pos, Block block, BlockPos from) {
        if (!canStandOn(world, pos.down())) {
            dropBlockAsItem(world, pos, state, 0);
            world.setBlockToAir(pos);
        }
    }

    // --- state ------------------------------------------------------------------------------------------

    @Override
    protected BlockStateContainer createBlockState() {
        return new BlockStateContainer(this, FACING);
    }

    @Override
    public IBlockState getStateFromMeta(int meta) {
        return getDefaultState().withProperty(FACING, EnumFacing.byHorizontalIndex(meta & 3));
    }

    @Override
    public int getMetaFromState(IBlockState state) {
        return state.getValue(FACING).getHorizontalIndex();
    }

    @Override
    public IBlockState getStateForPlacement(World world, BlockPos pos, EnumFacing facing, float hitX, float hitY, float hitZ,
                                            int meta, EntityLivingBase placer, EnumHand hand) {
        return getDefaultState().withProperty(FACING, placer.getHorizontalFacing());
    }

    @Override
    public boolean hasTileEntity(IBlockState state) {
        return true;
    }

    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return new TileBuildMarker();
    }

    @Override
    public void onBlockPlacedBy(World world, BlockPos pos, IBlockState state, EntityLivingBase placer, ItemStack stack) {
        TileEntity te = world.getTileEntity(pos);
        if (te instanceof TileBuildMarker && placer instanceof EntityPlayer) {
            TileBuildMarker m = (TileBuildMarker) te;
            m.owner = placer.getUniqueID();
            m.ownerName = placer.getName();
            m.markDirty();
        }
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player, EnumHand hand,
                                    EnumFacing facing, float hitX, float hitY, float hitZ) {
        TileEntity te = world.getTileEntity(pos);
        if (!(te instanceof TileBuildMarker)) return false;
        TileBuildMarker m = (TileBuildMarker) te;
        ItemStack held = player.getHeldItem(hand);
        if (com.electrifiedded.helpfulvillagers.item.ItemBlueprint.blueprintId(held) != null) {
            if (!world.isRemote) {
                player.sendStatusMessage(new TextComponentTranslation(m.insertSchema(player, held)
                        ? "msg.helpfulvillagers.build_schema_in" : "msg.helpfulvillagers.build_busy"), true);
            }
            return true;
        }
        if (hand != EnumHand.MAIN_HAND) return true;
        if (!world.isRemote && player instanceof net.minecraft.entity.player.EntityPlayerMP) {
            com.electrifiedded.helpfulvillagers.network.Net.channel.sendTo(new com.electrifiedded.helpfulvillagers.network.MsgBuildList(
                    pos, com.electrifiedded.helpfulvillagers.build.BlueprintStore.list(world)), (net.minecraft.entity.player.EntityPlayerMP) player);
        }
        return true;
    }

    @Override
    public void breakBlock(World world, BlockPos pos, IBlockState state) {
        TileEntity te = world.getTileEntity(pos);
        if (te instanceof TileBuildMarker && !world.isRemote) {
            TileBuildMarker m = (TileBuildMarker) te;
            if (!m.schema.isEmpty()) spawnAsEntity(world, pos, m.schema.copy());
            m.schema = ItemStack.EMPTY;
            // the builders' scaffolding goes with the site
            for (BlockPos p : new java.util.ArrayList<>(m.scaffold)) {
                IBlockState s = world.getBlockState(p);
                if (s.getBlock() == Blocks.DIRT || s.getBlock() == Blocks.COBBLESTONE || s.getBlock() == Blocks.LADDER) {
                    world.setBlockToAir(p);
                    spawnAsEntity(world, p, new ItemStack(s.getBlock()));
                }
            }
            m.scaffold.clear();
        }
        super.breakBlock(world, pos, state);
    }

    @Override
    @SideOnly(Side.CLIENT)
    public void randomDisplayTick(IBlockState state, World world, BlockPos pos, Random rand) {
        if (rand.nextInt(4) != 0) return;
        world.spawnParticle(EnumParticleTypes.VILLAGER_HAPPY, pos.getX() + 0.5, pos.getY() + 0.9, pos.getZ() + 0.5, 0, 0, 0);
    }
}
