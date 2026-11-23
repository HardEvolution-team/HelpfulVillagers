package com.electrifiedded.helpfulvillagers.command;

import com.electrifiedded.archaiclib.structure.BlockItems;
import com.electrifiedded.archaiclib.structure.Blueprint;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.structure.StructureBoundingBox;
import net.minecraft.world.gen.structure.StructureComponent;
import net.minecraft.world.gen.structure.StructureVillagePieces;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Developer tool behind {@code /hvdebug exportvillage <x> <y> <z>}: lets the game itself generate every plains
 * village building of 1.12 on a stone platform, then saves each one as a structure template into
 * {@code <world>/hv_export}. Those files are the built-in builder blueprints shipped in the jar.
 */
final class VillageExport {

    private VillageExport() {}

    /** A plains start piece whatever the biome at the spot (oak and cobblestone buildings). */
    private static final class PlainsStart extends StructureVillagePieces.Start {
        PlainsStart(WorldServer w, Random r, int x, int z) {
            super(w.getBiomeProvider(), 0, r, x, z, new ArrayList<>(), 0);
            this.structureType = 0;
            this.biome = Biomes.PLAINS;
            this.isZombieInfested = false;
        }
    }

    static String export(WorldServer w, BlockPos at) {
        File dir = new File(w.getSaveHandler().getWorldDirectory(), "hv_export");
        if (!dir.isDirectory() && !dir.mkdirs()) return "cannot create " + dir;
        String[] names = {"well", "lamp_post", "small_house", "hut", "butcher", "library", "big_house", "church", "smithy", "field_small", "field_large"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            int x = at.getX() + i * 28, y = at.getY(), z = at.getZ();
            // stone platform, air above
            for (BlockPos p : BlockPos.getAllInBoxMutable(new BlockPos(x - 4, y - 16, z - 4), new BlockPos(x + 24, y + 24, z + 24))) {
                w.setBlockState(p, p.getY() < y ? Blocks.STONE.getDefaultState() : Blocks.AIR.getDefaultState(), 2);
            }
            Random r = new Random(1234 + i);
            PlainsStart start = new PlainsStart(w, r, x, z);
            List<StructureComponent> list = new ArrayList<>();
            StructureVillagePieces.Village piece = make(names[i], start, list, r, x + 4, y, z + 18);
            if (piece == null) { out.append(names[i]).append(": no piece; "); continue; }
            StructureBoundingBox clip = new StructureBoundingBox(x - 8, 1, z - 8, x + 32, 255, z + 32);
            piece.addComponentParts(w, r, clip);
            StructureBoundingBox bb = piece.getBoundingBox();
            // no villagers in the template
            for (Entity e : w.getEntitiesWithinAABB(Entity.class, new AxisAlignedBB(x - 8, y - 20, z - 8, x + 32, y + 30, z + 32))) {
                if (!(e instanceof EntityPlayer)) e.setDead();
            }
            BlockPos min = new BlockPos(bb.minX, bb.minY, bb.minZ);
            // the well puts its roof one block above its own box
            int extra = names[i].equals("well") ? 1 : 0;
            BlockPos size = new BlockPos(bb.getXSize(), bb.getYSize() + extra, bb.getZSize());
            boolean field = names[i].startsWith("field");
            int ground = field ? 1 : Math.max(0, y - bb.minY);
            Blueprint raw = Blueprint.capture(w, min, size, EnumFacing.SOUTH, ground, "Minecraft village");
            List<Blueprint.Entry> blocks = new ArrayList<>();
            for (Blueprint.Entry e : raw.blocks) {
                // the platform around the well shaft is not part of the well
                boolean edge = e.pos.getX() == 0 || e.pos.getZ() == 0 || e.pos.getX() == size.getX() - 1 || e.pos.getZ() == size.getZ() - 1;
                Block b = e.state.getBlock();
                if (e.pos.getY() < ground && edge && (b == Blocks.STONE || b == Blocks.DIRT || b == Blocks.GRASS || b == Blocks.GRAVEL)) continue;
                // fields are built empty: sowing is the farmer's job
                if (BlockItems.isFarmCrop(e.state)) { blocks.add(new Blueprint.Entry(e.pos, Blocks.AIR.getDefaultState())); continue; }
                blocks.add(e);
            }
            // front from the doors; fields lie in the ground (farmland where the grass was)
            Blueprint bp = new Blueprint(raw.size, blocks, null, ground, "Minecraft village");
            try (FileOutputStream f = new FileOutputStream(new File(dir, names[i] + ".nbt"))) {
                CompressedStreamTools.writeCompressed(bp.toNBT(), f);
            } catch (Exception e) {
                return "write failed: " + e;
            }
            out.append(names[i]).append(' ').append(size.getX()).append('x').append(size.getY()).append('x').append(size.getZ())
                    .append(" ground=").append(ground).append(" front=").append(bp.front).append(" at ").append(min).append("; ");
        }
        return out.toString();
    }

    private static StructureVillagePieces.Village make(String name, PlainsStart s, List<StructureComponent> l, Random r, int x, int y, int z) {
        EnumFacing f = EnumFacing.NORTH;
        switch (name) {
            case "well": return new StructureVillagePieces.Well(s, 0, r, x, z);
            case "lamp_post": {
                StructureBoundingBox b = StructureVillagePieces.Torch.findPieceBox(s, l, r, x, y, z, f);
                return b == null ? null : new StructureVillagePieces.Torch(s, 0, r, b, f);
            }
            case "small_house": return StructureVillagePieces.House4Garden.createPiece(s, l, r, x, y, z, f, 0);
            case "hut": return StructureVillagePieces.WoodHut.createPiece(s, l, r, x, y, z, f, 0);
            case "butcher": return StructureVillagePieces.Hall.createPiece(s, l, r, x, y, z, f, 0);
            case "library": return StructureVillagePieces.House1.createPiece(s, l, r, x, y, z, f, 0);
            case "big_house": return StructureVillagePieces.House3.createPiece(s, l, r, x, y, z, f, 0);
            case "church": return StructureVillagePieces.Church.createPiece(s, l, r, x, y, z, f, 0);
            case "smithy": return StructureVillagePieces.House2.createPiece(s, l, r, x, y, z, f, 0);
            case "field_small": return StructureVillagePieces.Field2.createPiece(s, l, r, x, y, z, f, 0);
            case "field_large": return StructureVillagePieces.Field1.createPiece(s, l, r, x, y, z, f, 0);
            default: return null;
        }
    }
}
