package com.electrifiedded.helpfulvillagers.client.gui;

import com.electrifiedded.helpfulvillagers.gui.ContainerTeach;
import com.electrifiedded.helpfulvillagers.network.MsgAction;
import com.electrifiedded.helpfulvillagers.network.Net;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;

/** Lay out a recipe pattern (or use JEI/HEI "+") and press Teach or Forget; Reset restores the job's base list. */
public class GuiTeach extends GuiContainer {

    private final ContainerTeach container;
    private String message = "";
    private int messageTicks;

    public GuiTeach(ContainerTeach container) {
        super(container);
        this.container = container;
    }

    @Override
    public void initGui() {
        super.initGui();
        buttonList.add(new GuiButton(0, guiLeft + 90, guiTop + 58, 40, 20, I18n.format("helpfulvillagers.gui.teach_button")));
        buttonList.add(new GuiButton(3, guiLeft + 131, guiTop + 58, 40, 20, I18n.format("helpfulvillagers.gui.forget_button")));
        buttonList.add(new GuiButton(1, guiLeft + xSize + 4, guiTop + 4, 70, 20, I18n.format("helpfulvillagers.gui.reset_recipes")));
        buttonList.add(new GuiButton(2, guiLeft - 74, guiTop + 4, 70, 20, I18n.format("gui.back")));
    }

    public void showResult(String key) {
        message = I18n.format(key);
        messageTicks = 60;
    }

    @Override
    protected void actionPerformed(GuiButton b) {
        if (b.id == 0) Net.action(container.villager, MsgAction.TEACH_RECIPE);
        else if (b.id == 1) Net.action(container.villager, MsgAction.RESET_RECIPES);
        else if (b.id == 2) Net.action(container.villager, MsgAction.CRAFT_MENU);
        else if (b.id == 3) Net.action(container.villager, MsgAction.FORGET_RECIPE);
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (messageTicks > 0) messageTicks--;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (messageTicks > 0) drawCenteredString(fontRenderer, message, width / 2, guiTop - 12, 0xFFFF55);
        for (GuiButton b : buttonList) {
            if (b.isMouseOver() && (b.id == 0 || b.id == 3 || b.id == 1)) {
                String k = b.id == 0 ? "teach_hint" : b.id == 3 ? "forget_hint" : "reset_hint";
                drawHoveringText(fontRenderer.listFormattedStringToWidth(I18n.format("helpfulvillagers.gui." + k), 180), mouseX, mouseY);
                return;
            }
        }
        renderHoveredToolTip(mouseX, mouseY);
    }

    @Override
    protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        fontRenderer.drawString(I18n.format("helpfulvillagers.gui.teach"), 28, 6, 0x404040);
        fontRenderer.drawString(I18n.format("container.inventory"), 8, ySize - 94, 0x404040);
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        GlStateManager.color(1F, 1F, 1F, 1F);
        mc.getTextureManager().bindTexture(Tex.CRAFTING_TABLE);
        drawTexturedModalRect(guiLeft, guiTop, 0, 0, xSize, ySize);
    }
}
