package com.electrifiedded.helpfulvillagers.village;

import com.electrifiedded.archaiclib.storage.StorageAccess;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@code config/helpfulvillagers/storages.txt}: which blocks villagers treat as hall storages. Without rules any
 * modded inventory that looks like storage (chests, barrels, crates, drawers... see ArchaicLib StorageAccess)
 * is used and machines are skipped; the file overrides that guess. Reload with {@code /hvdebug reloadrecipes}.
 */
public final class StorageRules {

    private StorageRules() {}

    private static File file;

    private static final List<String> DEFAULTS = Arrays.asList(
            "# Which blocks Helpful Villagers use as storages (next to a guild hall room).",
            "# By default every inventory that looks like a storage is used: vanilla chests, shulker boxes and",
            "# modded chests, barrels, crates, drawers, cabinets... Furnaces, hoppers and machines are skipped.",
            "# Override the guess per block registry name:",
            "#   modid:block     always a storage      (a leading + is allowed too)",
            "#   -modid:block    never a storage",
            "#   modid:*  /  modid:prefix*   wildcards",
            "# Later lines win. Reload in game with /hvdebug reloadrecipes",
            "",
            "# examples:",
            "# +ironchest:*",
            "# -storagedrawers:controller",
            "-minecraft:ender_chest");

    public static void init(File configDir) {
        file = new File(configDir, "helpfulvillagers/storages.txt");
    }

    /** Re-reads the file (writing the default one first); returns problems for the command output. */
    public static synchronized List<String> reload() {
        List<String> problems = new ArrayList<>();
        StorageAccess.clearRules();
        if (file == null) return problems;
        try {
            if (!file.exists()) {
                file.getParentFile().mkdirs();
                Files.write(file.toPath(), DEFAULTS, StandardCharsets.UTF_8);
            }
            int n = 0;
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                n++;
                if (!StorageAccess.addRuleLine(line)) problems.add("storages.txt:" + n + " '" + line.trim() + "'");
            }
        } catch (Exception e) {
            problems.add("storages.txt: " + e.getMessage());
            HelpfulVillagers.LOG.warn("Could not read {}", file, e);
        }
        return problems;
    }
}
