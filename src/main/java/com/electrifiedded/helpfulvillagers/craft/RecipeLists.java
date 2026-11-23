package com.electrifiedded.helpfulvillagers.craft;

import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.entity.Profession;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The base recipe list of every crafting job, one editable text file per job in
 * {@code config/helpfulvillagers/recipes/<job>.txt}. Missing files are written with the built-in defaults.
 * Reload in game with {@code /hvdebug reloadrecipes}.
 *
 * <pre>
 * # comment
 * minecraft:stick        every metadata of an item
 * ic2:plate@4            only this metadata
 * ic2:*                  every item of a mod
 * ore:circuitBasic       everything in an ore dictionary entry
 * -ic2:te                exclusion (exclusions always win)
 * </pre>
 */
public final class RecipeLists {

    private static final class Entry {
        final boolean exclude;
        final String modId;      // "mod:*"
        final Item item;         // item, optionally with meta
        final int meta;          // -1 = any
        final String ore;        // "ore:name"

        Entry(boolean exclude, String modId, Item item, int meta, String ore) {
            this.exclude = exclude;
            this.modId = modId;
            this.item = item;
            this.meta = meta;
            this.ore = ore;
        }

        boolean matches(ItemStack s) {
            if (modId != null) {
                ResourceLocation id = s.getItem().getRegistryName();
                return id != null && id.getNamespace().equals(modId);
            }
            if (item != null) return s.getItem() == item && (meta < 0 || s.getMetadata() == meta);
            if (ore != null) {
                for (int id : OreDictionary.getOreIDs(s)) if (OreDictionary.getOreName(id).equals(ore)) return true;
            }
            return false;
        }
    }

    private static final Map<Profession, List<Entry>> LISTS = new EnumMap<>(Profession.class);
    private static File dir;

    private RecipeLists() {}

    public static void init(File configDir) {
        dir = new File(configDir, "helpfulvillagers/recipes");
    }

    /** (Re)reads every list; call once items and recipes are registered. Returns problems found. */
    public static synchronized List<String> reload() {
        List<String> problems = new ArrayList<>();
        LISTS.clear();
        if (dir == null) return problems;
        if (!dir.isDirectory() && !dir.mkdirs()) problems.add("cannot create " + dir);
        for (Profession p : Profession.values()) {
            if (!p.hasRecipeList()) continue;
            File f = new File(dir, p.name + ".txt");
            if (p == Profession.CRAFTER && f.exists() && isOldCrafterDefault(f)) {
                // 1.1.0 dev builds gave the crafter a big default list; it now learns everything from players
                File bak = new File(dir, f.getName() + ".old");
                if (!bak.exists() && !f.renameTo(bak)) problems.add("cannot back up " + f);
                if (f.exists() && !f.delete()) problems.add("cannot replace " + f);
            }
            if (p == Profession.CRAFTER && f.exists() && isEmptyCrafterDefault(f)) {
                // 1.2-1.5 wrote an empty crafter list; the crafter now starts with all vanilla recipes
                if (!f.delete()) problems.add("cannot replace " + f);
            }
            if (!f.exists()) writeDefaults(p, f, problems);
            List<Entry> entries = new ArrayList<>();
            try {
                int n = 0;
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    n++;
                    Entry e = parse(line, f.getName() + ":" + n, problems);
                    if (e != null) entries.add(e);
                }
            } catch (IOException ex) {
                problems.add("cannot read " + f + ": " + ex.getMessage());
            }
            LISTS.put(p, entries);
        }
        for (String s : problems) HelpfulVillagers.LOG.warn("Recipe lists: {}", s);
        return problems;
    }

    /** The untouched empty crafter list of older versions (only comments). */
    private static boolean isEmptyCrafterDefault(File f) {
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            if (!lines.contains("# The crafter has no base recipes and learns everything from players (Teach screen).")) return false;
            for (String l : lines) {
                String t = l.trim();
                if (!t.isEmpty() && !t.startsWith("#")) return false;
            }
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean isOldCrafterDefault(File f) {
        try {
            return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8).contains("# --- vanilla mechanisms and components ---");
        } catch (IOException ex) {
            return false;
        }
    }

    private static Entry parse(String raw, String where, List<String> problems) {
        String line = raw;
        int hash = line.indexOf('#');
        if (hash >= 0) line = line.substring(0, hash);
        line = line.trim();
        if (line.isEmpty()) return null;
        boolean exclude = line.startsWith("-");
        if (exclude) line = line.substring(1).trim();
        if (line.startsWith("ore:")) return new Entry(exclude, null, null, -1, line.substring(4));
        if (line.endsWith(":*")) return new Entry(exclude, line.substring(0, line.length() - 2).toLowerCase(Locale.ROOT), null, -1, null);
        int meta = -1;
        int at = line.lastIndexOf('@');
        if (at > 0) {
            try {
                meta = Integer.parseInt(line.substring(at + 1).trim());
            } catch (NumberFormatException ex) {
                problems.add(where + ": bad metadata in '" + raw.trim() + "'");
                return null;
            }
            line = line.substring(0, at).trim();
        }
        Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(line));
        if (item == null) {
            // items of mods that are not installed are silently skipped
            String mod = new ResourceLocation(line).getNamespace();
            if (net.minecraftforge.fml.common.Loader.isModLoaded(mod) || "minecraft".equals(mod)) problems.add(where + ": unknown item " + line);
            return null;
        }
        return new Entry(exclude, null, item, meta, null);
    }

    private static void writeDefaults(Profession p, File f, List<String> problems) {
        List<String> out = new ArrayList<>();
        out.add("# Base recipes of the " + p.name + " (Helpful Villagers). One entry per line:");
        out.add("#   minecraft:stick      every metadata of an item");
        out.add("#   ic2:plate@4          only this metadata");
        out.add("#   ic2:*                every item of a mod");
        out.add("#   ore:circuitBasic     everything in an ore dictionary entry");
        out.add("#   -ic2:te              exclusion (always wins)");
        out.add("# Entries of mods that are not installed are ignored. Players can still teach extra recipes in game.");
        out.add("# Reload with /hvdebug reloadrecipes");
        out.add("");
        out.addAll(p.defaultRecipeLines());
        try {
            Files.write(f.toPath(), out, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            problems.add("cannot write " + f + ": " + ex.getMessage());
        }
    }

    private static List<Entry> list(Profession p) {
        List<Entry> l = LISTS.get(p);
        return l == null ? Collections.emptyList() : l;
    }

    /** Whether the job's base list covers this item. */
    public static boolean covers(Profession p, ItemStack s) {
        if (s.isEmpty()) return false;
        boolean in = false;
        for (Entry e : list(p)) {
            if (!e.matches(s)) continue;
            if (e.exclude) return false;
            in = true;
        }
        return in;
    }

    public static boolean hasAny(Profession p) {
        for (Entry e : list(p)) if (!e.exclude) return true;
        return false;
    }

    /** Every recipe output the job's base list covers. */
    public static List<ItemStack> outputs(Profession p) {
        List<ItemStack> out = new ArrayList<>();
        if (!hasAny(p)) return out;
        for (ItemStack s : RecipeIndex.allOutputs()) if (covers(p, s)) out.add(s.copy());
        return out;
    }
}
