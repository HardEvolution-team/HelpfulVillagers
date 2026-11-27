package com.electrifiedded.helpfulvillagers.compat;

import com.electrifiedded.archaiclib.jei.ArchaicJei;
import com.electrifiedded.archaiclib.jei.ArchaicJei.InfoEntry;
import com.electrifiedded.archaiclib.jei.ArchaicJei.Layer;
import com.electrifiedded.helpfulvillagers.block.ModBlocks;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;

import java.util.ArrayList;
import java.util.List;

/** JEI/HEI pages: every profession (guild hall, tools, what it does) and the marker items. Safe without JEI. */
public final class HVJei {

    private HVJei() {}

    private static final String P = "helpfulvillagers.jei.";

    private static ItemStack[] stacks(Item... items) {
        ItemStack[] a = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) a[i] = new ItemStack(items[i]);
        return a;
    }

    private static ItemStack[] symbol(Profession p) {
        switch (p) {
            case CRAFTER: return stacks(Item.getItemFromBlock(Blocks.CRAFTING_TABLE));
            case MERCHANT: return stacks(Items.EMERALD);
            case BUILDER: return stacks(Items.WOODEN_SHOVEL, Items.BRICK);
            default:
                List<Item> t = p.tools;
                return t.isEmpty() ? new ItemStack[0] : stacks(t.toArray(new Item[0]));
        }
    }

    private static InfoEntry profession(Profession p) {
        ItemStack[] sym = symbol(p);
        InfoEntry e = new InfoEntry("helpfulvillagers.profession." + p.name).entity(w -> {
            EntityHelpfulVillager v = new EntityHelpfulVillager(w);
            v.setJob(p);
            if (!p.tools.isEmpty()) v.setHeldItem(EnumHand.MAIN_HAND, new ItemStack(p.tools.get(Math.min(2, p.tools.size() - 1))));
            return v;
        });
        if (p.needsHall() && sym.length > 0) {
            e.layer(new Layer(P + "hall_front", "#####", "#   #", "#s  #", "## ##", "##d##")
                    .where('#', new ItemStack(Blocks.PLANKS), new ItemStack(Blocks.COBBLESTONE))
                    .where('s', sym)
                    .where('d', new ItemStack(Items.OAK_DOOR)));
        }
        if (!p.tools.isEmpty()) e.extras(P + "tools", stacks(p.tools.toArray(new Item[0])));
        e.lines(P + "job." + p.name);
        return e;
    }

    private static List<InfoEntry> professions() {
        List<InfoEntry> l = new ArrayList<>();
        l.add(new InfoEntry(P + "page.basics").icon(new ItemStack(Items.ITEM_FRAME))
                .extras(P + "items", new ItemStack(Items.ITEM_FRAME), new ItemStack(Items.OAK_DOOR), new ItemStack(Items.EMERALD))
                .lines(P + "page.basics.desc"));
        for (Profession p : Profession.values()) if (p != Profession.VILLAGER) l.add(profession(p));
        return l;
    }

    private static List<InfoEntry> markers() {
        List<InfoEntry> l = new ArrayList<>();
        if (ModBlocks.QUARRY_MARKER_ITEM != null) {
            ItemStack m = new ItemStack(ModBlocks.QUARRY_MARKER_ITEM);
            l.add(new InfoEntry("tile.helpfulvillagers.quarry_marker.name").icon(m).output(m)
                    .extras(P + "upgrade_items", new ItemStack(Items.MAP))
                    .lines(P + "quarry_marker.desc"));
        }
        if (ModBlocks.BUILD_MARKER_ITEM != null) {
            ItemStack m = new ItemStack(ModBlocks.BUILD_MARKER_ITEM);
            l.add(new InfoEntry("tile.helpfulvillagers.builder_marker.name").icon(m).output(m)
                    .lines(P + "build_marker.desc"));
        }
        if (ModBlocks.BLUEPRINT != null) {
            ItemStack m = new ItemStack(ModBlocks.BLUEPRINT);
            l.add(new InfoEntry("item.helpfulvillagers.blueprint.name").icon(m).output(m)
                    .lines(P + "blueprint.desc"));
        }
        return l;
    }

    public static void register() {
        ArchaicJei.registerInfoCategory(new ArchaicJei.InfoCategory("helpfulvillagers.professions", "Helpful Villagers",
                P + "cat.professions", new ItemStack(Items.ITEM_FRAME), HVJei::professions));
        ArchaicJei.registerInfoCategory(new ArchaicJei.InfoCategory("helpfulvillagers.markers", "Helpful Villagers",
                P + "cat.markers", ModBlocks.QUARRY_MARKER_ITEM == null ? ItemStack.EMPTY : new ItemStack(ModBlocks.QUARRY_MARKER_ITEM), HVJei::markers));
    }
}
