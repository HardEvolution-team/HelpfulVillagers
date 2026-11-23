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
 * Miner's marker torch: looks and collides like a standing torch, gives torch light, and marks one corner
 * of a quarry. The pit extends forward (the way the player looked when placing it) and to the right.
 * Right-click opens the settings; right-click with an upgrade item (an empty map by default) adds a chunk.
 */
public class BlockQuarryMarker extends Block {

    public static final PropertyDirection FACING = PropertyDirection.create("facing", EnumFacing.Plane.HORIZONTAL);
    private static final AxisAlignedBB TORCH_AABB = new AxisAlignedBB(0.4D, 0.0D, 0.4D, 0.6D, 0.6D, 0.6D);

    public BlockQuarryMarker() {
        super(Material.CIRCUITS);
        setRegistryName(HelpfulVillagers.MODID, "quarry_marker");
        setTranslationKey(HelpfulVillagers.MODID + ".quarry_marker");
        setCreativeTab(CreativeTabs.TOOLS);
        setHardness(0.0F);
        setLightLevel(0.9375F);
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
        return new TileQuarryMarker();
    }

    @Override
    public void onBlockPlacedBy(World world, BlockPos pos, IBlockState state, EntityLivingBase placer, ItemStack stack) {
        TileEntity te = world.getTileEntity(pos);
        if (te instanceof TileQuarryMarker && placer instanceof EntityPlayer) {
            TileQuarryMarker m = (TileQuarryMarker) te;
            m.owner = placer.getUniqueID();
            m.ownerName = placer.getName();
            m.layer = m.area().top;
            m.markDirty();
        }
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player, EnumHand hand,
                                    EnumFacing facing, float hitX, float hitY, float hitZ) {
        TileEntity te = world.getTileEntity(pos);
        if (!(te instanceof TileQuarryMarker)) return false;
        TileQuarryMarker m = (TileQuarryMarker) te;
        ItemStack held = player.getHeldItem(hand);
        if (TileQuarryMarker.isUpgradeItem(held)) {
            if (!world.isRemote) {
                if (m.tryUpgrade(player, held)) {
                    player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.quarry_upgraded",
                            m.maxSize(), m.maxSize()), true);
                } else {
                    player.sendStatusMessage(new TextComponentTranslation("msg.helpfulvillagers.quarry_max"), true);
                }
            }
            return true;
        }
        if (hand != EnumHand.MAIN_HAND) return true;
        if (world.isRemote) HelpfulVillagers.proxy.openMarker(pos);
        return true;
    }

    @Override
    public void breakBlock(World world, BlockPos pos, IBlockState state) {
        TileEntity te = world.getTileEntity(pos);
        if (te instanceof TileQuarryMarker) {
            for (ItemStack s : ((TileQuarryMarker) te).upgrades) spawnAsEntity(world, pos, s.copy());
            ((TileQuarryMarker) te).upgrades.clear();
        }
        super.breakBlock(world, pos, state);
    }

    @Override
    @SideOnly(Side.CLIENT)
    public void randomDisplayTick(IBlockState state, World world, BlockPos pos, Random rand) {
        double x = pos.getX() + 0.5, y = pos.getY() + 0.7, z = pos.getZ() + 0.5;
        world.spawnParticle(EnumParticleTypes.SMOKE_NORMAL, x, y, z, 0, 0, 0);
        world.spawnParticle(EnumParticleTypes.FLAME, x, y, z, 0, 0, 0);
    }
}
