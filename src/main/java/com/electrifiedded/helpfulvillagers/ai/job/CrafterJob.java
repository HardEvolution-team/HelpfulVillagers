package com.electrifiedded.helpfulvillagers.ai.job;

import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import net.minecraft.item.ItemStack;

/**
 * Crafters never go out gathering: they stay in their workshop the whole day and work through the
 * village craft queue (player orders first, then tools other workers need), using the hall's crafting
 * table and furnace. Leftover tools and by-products are put back into the chests.
 */
public class CrafterJob extends WorkerJob {

    CrafterJob(EntityHelpfulVillager v) {
        super(v);
    }

    /** "Not gathering" all day, so the worker loop takes villager orders too and rests in the hall between orders. */
    @Override
    protected boolean worksNow() {
        return false;
    }

    @Override
    protected void work() {}

    @Override
    protected int keep(ItemStack stack) {
        return 0;
    }
}
