package com.electrifiedded.helpfulvillagers.gui;

import com.electrifiedded.archaiclib.ghost.GhostSlot;
import com.electrifiedded.archaiclib.ghost.GhostSlots;
import com.electrifiedded.archaiclib.ghost.IGhostGridContainer;
import com.electrifiedded.helpfulvillagers.entity.EntityHelpfulVillager;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ClickType;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryCraftResult;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.world.World;

/**
 * "Teach Recipe": the player lays out a recipe on a 3x3 pattern grid (ghost copies, nothing is used up),
 * the result slot previews it. JEI/HEI "+" fills the grid from any crafting recipe. Teach lets the villager
 * remember that item, Forget removes it from this villager.
 */
public class ContainerTeach extends Container implements IGhostGridContainer {

    private static final int[] GRID_SLOTS = {1, 2, 3, 4, 5, 6, 7, 8, 9};

    public final EntityHelpfulVillager villager;
    public final InventoryCrafting grid = new InventoryCrafting(this, 3, 3);
    private final InventoryCraftResult result = new InventoryCraftResult();
    private final World world;

    public ContainerTeach(InventoryPlayer playerInv, EntityHelpfulVillager villager) {
        this.villager = villager;
        this.world = playerInv.player.world;
        addSlotToContainer(new Slot(result, 0, 124, 35) {
            @Override
            public boolean isItemValid(ItemStack stack) {
                return false;
            }

            @Override
            public boolean canTakeStack(EntityPlayer player) {
                return false;
            }
        });
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) addSlotToContainer(new GhostSlot(grid, c + r * 3, 30 + c * 18, 17 + r * 18));
        }
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 9; c++) addSlotToContainer(new Slot(playerInv, c + r * 9 + 9, 8 + c * 18, 84 + r * 18));
        }
        for (int c = 0; c < 9; c++) addSlotToContainer(new Slot(playerInv, c, 8 + c * 18, 142));
    }

    @Override
    public int[] ghostGridSlots() {
        return GRID_SLOTS;
    }

    /** The recipe the pattern currently matches, or null. */
    public IRecipe matchingRecipe() {
        return CraftingManager.findMatchingRecipe(grid, world);
    }

    @Override
    public void onCraftMatrixChanged(IInventory inv) {
        result.setInventorySlotContents(0, CraftingManager.findMatchingResult(grid, world));
    }

    @Override
    public ItemStack slotClick(int slotId, int dragType, ClickType type, EntityPlayer player) {
        if (GhostSlots.slotClick(this, slotId, dragType, type, player)) return ItemStack.EMPTY;
        if (slotId == 0) return ItemStack.EMPTY;
        return super.slotClick(slotId, dragType, type, player);
    }

    @Override
    public boolean canMergeSlot(ItemStack stack, Slot slot) {
        return !(slot instanceof GhostSlot) && slot.slotNumber != 0 && super.canMergeSlot(stack, slot);
    }

    @Override
    public boolean canDragIntoSlot(Slot slot) {
        return !(slot instanceof GhostSlot) && slot.slotNumber != 0;
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        return villager.isEntityAlive() && player.getDistanceSq(villager) < 64;
    }

    /** Shift-click in the player inventory copies the item into the pattern; nothing is moved. */
    @Override
    public ItemStack transferStackInSlot(EntityPlayer player, int index) {
        if (index < 10) return ItemStack.EMPTY;
        return GhostSlots.shiftClickInto(this, GRID_SLOTS, inventorySlots.get(index));
    }
}
