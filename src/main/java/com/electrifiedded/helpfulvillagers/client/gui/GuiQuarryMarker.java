package com.electrifiedded.helpfulvillagers.client.gui;

import com.electrifiedded.helpfulvillagers.block.TileQuarryMarker;
import com.electrifiedded.helpfulvillagers.network.MsgMarker;
import com.electrifiedded.helpfulvillagers.network.Net;
import com.electrifiedded.helpfulvillagers.quarry.QuarryArea;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.client.config.GuiSlider;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Settings of a quarry marker torch: sliders for the area, toggles, and what the miners are doing. */
public class GuiQuarryMarker extends GuiScreen implements GuiSlider.ISlider {

    private static final int W = 256, H = 206;

    private final BlockPos pos;
    private int left, top;
    private int lastMaxSize = -1;
    private boolean lastStarted;
    private final Map<Integer, Integer> pending = new HashMap<>();

    private Slider sWidth, sLength, sBottom, sAbove, sMiners;
    private GuiButton side, border, junk, pause, reset;

    public GuiQuarryMarker(BlockPos pos) {
        this.pos = pos;
    }

    private TileQuarryMarker te() {
        TileEntity t = mc.world == null ? null : mc.world.getTileEntity(pos);
        return t instanceof TileQuarryMarker ? (TileQuarryMarker) t : null;
    }

    /** Slider that shows "all" at the top of the miners range and keeps the field it edits. */
    private final class Slider extends GuiSlider {
        final int field;

        Slider(int field, int x, int y, String key, int min, int max, int cur) {
            super(field, x, y, 150, 20, I18n.format(key) + ": ", "", min, Math.max(min + 1, max), cur, false, true, GuiQuarryMarker.this);
            this.field = field;
            updateSlider();
        }

        @Override
        public void updateSlider() {
            super.updateSlider();
            if (field == TileQuarryMarker.F_MINERS && getValueInt() >= TileQuarryMarker.MAX_MINERS) {
                displayString = dispString + I18n.format("gui.helpfulvillagers.quarry.all");
            } else if (field == TileQuarryMarker.F_BOTTOM) {
                displayString = dispString + "Y " + getValueInt();
            }
        }
    }

    @Override
    public void initGui() {
        TileQuarryMarker te = te();
        if (te == null) {
            mc.displayGuiScreen(null);
            return;
        }
        buttonList.clear();
        left = (this.width - W) / 2;
        top = (this.height - H) / 2;
        int x = left + 8, y = top + 20;
        QuarryArea a = te.area();
        int max = te.maxSize();
        lastMaxSize = max;
        lastStarted = te.started;
        sWidth = add(new Slider(TileQuarryMarker.F_WIDTH, x, y, "gui.helpfulvillagers.quarry.width", QuarryArea.MIN_SIZE, max, pendingOr(TileQuarryMarker.F_WIDTH, te.width)));
        sLength = add(new Slider(TileQuarryMarker.F_LENGTH, x, y + 22, "gui.helpfulvillagers.quarry.length", QuarryArea.MIN_SIZE, max, pendingOr(TileQuarryMarker.F_LENGTH, te.length)));
        sBottom = add(new Slider(TileQuarryMarker.F_BOTTOM, x, y + 44, "gui.helpfulvillagers.quarry.bottom", 1, a.ground, pendingOr(TileQuarryMarker.F_BOTTOM, te.bottom)));
        sAbove = add(new Slider(TileQuarryMarker.F_ABOVE, x, y + 66, "gui.helpfulvillagers.quarry.above", 0, TileQuarryMarker.MAX_ABOVE, pendingOr(TileQuarryMarker.F_ABOVE, te.above)));
        sMiners = add(new Slider(TileQuarryMarker.F_MINERS, x, y + 88, "gui.helpfulvillagers.quarry.miners", 1, TileQuarryMarker.MAX_MINERS, pendingOr(TileQuarryMarker.F_MINERS, te.maxMiners)));
        int bx = left + 164;
        side = addButton(new GuiButton(100 + TileQuarryMarker.F_MIRROR, bx, y, 84, 20, ""));
        border = addButton(new GuiButton(100 + TileQuarryMarker.F_BORDER, bx, y + 22, 84, 20, ""));
        junk = addButton(new GuiButton(100 + TileQuarryMarker.F_JUNK, bx, y + 44, 84, 20, ""));
        pause = addButton(new GuiButton(100 + TileQuarryMarker.F_PAUSE, bx, y + 66, 84, 20, ""));
        reset = addButton(new GuiButton(100 + TileQuarryMarker.F_RESET, bx, y + 88, 84, 20, I18n.format("gui.helpfulvillagers.quarry.reset")));
        refreshButtons(te);
    }

    private int pendingOr(int field, int v) {
        return pending.getOrDefault(field, v);
    }

    private Slider add(Slider s) {
        buttonList.add(s);
        return s;
    }

    private void refreshButtons(TileQuarryMarker te) {
        boolean locked = te.started;
        sWidth.enabled = sLength.enabled = sAbove.enabled = side.enabled = !locked;
        side.displayString = I18n.format(te.mirror ? "gui.helpfulvillagers.quarry.left" : "gui.helpfulvillagers.quarry.right");
        border.displayString = I18n.format(te.showBorder ? "gui.helpfulvillagers.quarry.border_on" : "gui.helpfulvillagers.quarry.border_off");
        junk.displayString = I18n.format(te.discardJunk ? "gui.helpfulvillagers.quarry.junk_void" : "gui.helpfulvillagers.quarry.junk_keep");
        pause.displayString = I18n.format(te.paused ? "gui.helpfulvillagers.quarry.paused" : "gui.helpfulvillagers.quarry.working");
    }

    @Override
    public void updateScreen() {
        TileQuarryMarker te = te();
        if (te == null || mc.player.getDistanceSq(pos) > 64) {
            mc.displayGuiScreen(null);
            return;
        }
        boolean dragging = false;
        for (GuiButton b : buttonList) if (b instanceof GuiSlider && ((GuiSlider) b).dragging) dragging = true;
        if (!dragging && (te.maxSize() != lastMaxSize || te.started != lastStarted)) initGui();
        else refreshButtons(te);
    }

    @Override
    public void onChangeSliderValue(GuiSlider slider) {
        if (slider instanceof Slider) pending.put(((Slider) slider).field, slider.getValueInt());
    }

    @Override
    protected void mouseReleased(int mouseX, int mouseY, int state) {
        super.mouseReleased(mouseX, mouseY, state);
        flush();
    }

    private void flush() {
        for (Map.Entry<Integer, Integer> e : pending.entrySet()) {
            Net.channel.sendToServer(new MsgMarker(pos, e.getKey(), e.getValue()));
        }
        pending.clear();
    }

    @Override
    protected void actionPerformed(GuiButton b) throws IOException {
        if (b.id >= 100) Net.channel.sendToServer(new MsgMarker(pos, b.id - 100, 0));
    }

    @Override
    public void onGuiClosed() {
        flush();
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        TileQuarryMarker te = te();
        if (te == null) return;
        // panel
        drawRect(left - 1, top - 1, left + W + 1, top + H + 1, 0xFF101010);
        drawRect(left, top, left + W, top + H, 0xFF3A3A3A);
        drawRect(left + 2, top + 2, left + W - 2, top + 16, 0xFF2A2A2A);
        drawCenteredString(fontRenderer, I18n.format("gui.helpfulvillagers.quarry.title"), left + W / 2, top + 5, 0xFFE0A0);
        super.drawScreen(mouseX, mouseY, partialTicks);

        int y = top + 134;
        int x = left + 8;
        int max = te.maxSize();
        drawString(fontRenderer, I18n.format("gui.helpfulvillagers.quarry.upgrades", te.upgrades.size(), TileQuarryMarker.maxUpgrades(), max, max), x, y, 0xC0C0C0);
        y += 11;
        QuarryArea a = te.area();
        String state;
        if (te.finished) state = I18n.format("gui.helpfulvillagers.quarry.state_done");
        else if (te.paused) state = I18n.format("gui.helpfulvillagers.quarry.state_paused");
        else if (!te.started && te.workerNames.isEmpty()) state = I18n.format("gui.helpfulvillagers.quarry.state_waiting");
        else {
            int done = Math.max(0, a.top - te.currentLayer());
            int pct = a.layers() <= 0 ? 0 : done * 100 / a.layers();
            state = I18n.format("gui.helpfulvillagers.quarry.state_digging", te.currentLayer(), a.bottom, pct,
                    te.tasksLeft < 0 ? "?" : String.valueOf(te.tasksLeft));
        }
        drawString(fontRenderer, state, x, y, 0xFFFFFF);
        y += 11;
        String limit = te.maxMiners >= TileQuarryMarker.MAX_MINERS ? "∞" : String.valueOf(te.maxMiners);
        String names = te.workerNames.isEmpty() ? I18n.format("gui.helpfulvillagers.quarry.nobody") : String.join(", ", te.workerNames);
        for (String line : fontRenderer.listFormattedStringToWidth(
                I18n.format("gui.helpfulvillagers.quarry.workers", te.workerNames.size(), limit) + " " + names, W - 16)) {
            if (y > top + H - 22) break;
            drawString(fontRenderer, line, x, y, 0xA0E0A0);
            y += 10;
        }
        if (!te.note.isEmpty()) {
            drawString(fontRenderer, I18n.format("gui.helpfulvillagers.quarry.note." + te.note), x, top + H - 22, 0xFF8060);
        }
        drawString(fontRenderer, I18n.format(te.started ? "gui.helpfulvillagers.quarry.hint_locked" : "gui.helpfulvillagers.quarry.hint"),
                x, top + H - 11, 0x909090);
    }
}
