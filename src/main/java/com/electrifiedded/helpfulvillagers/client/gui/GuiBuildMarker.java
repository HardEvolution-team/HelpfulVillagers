package com.electrifiedded.helpfulvillagers.client.gui;

import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.block.TileBuildMarker;
import com.electrifiedded.helpfulvillagers.build.BlueprintStore;
import com.electrifiedded.helpfulvillagers.client.ClientBlueprints;
import com.electrifiedded.helpfulvillagers.network.MsgBuildField;
import com.electrifiedded.helpfulvillagers.network.Net;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.client.config.GuiSlider;
import org.lwjgl.input.Mouse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builder's marker screen: the list of buildings (village houses, path, every structure of this world) on the
 * left, placement (turn, mirror, height, side shift, path length and width) and site switches on the right,
 * progress, builders and missing materials below.
 */
public class GuiBuildMarker extends GuiScreen implements GuiSlider.ISlider {

    private static final int W = 320, H = 236;
    private static final int ROW = 12, ROWS = 13;

    private final BlockPos pos;
    private List<BlueprintStore.Info> entries;
    private int left, top, scroll;
    private boolean lastLocked;
    private boolean lastPath;
    private final Map<Integer, Integer> pending = new HashMap<>();
    private final List<GuiButton> geometry = new ArrayList<>();

    private GuiButton turn, mirror, projection, foundation, pause, reset, eject;

    public GuiBuildMarker(BlockPos pos, List<BlueprintStore.Info> entries) {
        this.pos = pos;
        this.entries = entries;
    }

    public BlockPos pos() {
        return pos;
    }

    public void setEntries(List<BlueprintStore.Info> e) {
        entries = e;
    }

    private TileBuildMarker te() {
        TileEntity t = mc.world == null ? null : mc.world.getTileEntity(pos);
        return t instanceof TileBuildMarker ? (TileBuildMarker) t : null;
    }

    private final class Slider extends GuiSlider {
        final int field;

        Slider(int field, int x, int y, String key, int min, int max, int cur) {
            super(field, x, y, 154, 20, I18n.format(key) + ": ", "", min, max, cur, false, true, GuiBuildMarker.this);
            this.field = field;
            updateSlider();
        }

        @Override
        public void updateSlider() {
            super.updateSlider();
            if (field == TileBuildMarker.F_BUILDERS && getValueInt() >= TileBuildMarker.MAX_BUILDERS) {
                displayString = dispString + I18n.format("gui.helpfulvillagers.quarry.all");
            }
        }
    }

    @Override
    public void initGui() {
        TileBuildMarker te = te();
        if (te == null) {
            mc.displayGuiScreen(null);
            return;
        }
        buttonList.clear();
        geometry.clear();
        left = (this.width - W) / 2;
        top = (this.height - H) / 2;
        int bx = left + W - 162, y = top + 18;
        lastLocked = te.started && !te.finished;
        lastPath = te.isPathMode();
        if (lastPath) {
            geometry.add(add(new Slider(TileBuildMarker.F_LENGTH, bx, y, "gui.helpfulvillagers.build.length", 1, TileBuildMarker.MAX_PATH, pendingOr(TileBuildMarker.F_LENGTH, te.pathLength))));
            geometry.add(add(new Slider(TileBuildMarker.F_WIDTH, bx, y + 22, "gui.helpfulvillagers.build.width", 1, 3, pendingOr(TileBuildMarker.F_WIDTH, te.pathWidth))));
        } else {
            turn = addButton(new GuiButton(100 + TileBuildMarker.F_TURN, bx, y, 76, 20, ""));
            mirror = addButton(new GuiButton(100 + TileBuildMarker.F_MIRROR, bx + 78, y, 76, 20, ""));
            geometry.add(turn);
            geometry.add(mirror);
            geometry.add(add(new Slider(TileBuildMarker.F_UP, bx, y + 22, "gui.helpfulvillagers.build.up", -TileBuildMarker.MAX_SHIFT, TileBuildMarker.MAX_SHIFT, pendingOr(TileBuildMarker.F_UP, te.up))));
        }
        geometry.add(add(new Slider(TileBuildMarker.F_SIDE, bx, y + 44, "gui.helpfulvillagers.build.side", -TileBuildMarker.MAX_SHIFT, TileBuildMarker.MAX_SHIFT, pendingOr(TileBuildMarker.F_SIDE, te.side))));
        add(new Slider(TileBuildMarker.F_BUILDERS, bx, y + 66, "gui.helpfulvillagers.build.builders", 1, TileBuildMarker.MAX_BUILDERS, pendingOr(TileBuildMarker.F_BUILDERS, te.maxBuilders)));
        projection = addButton(new GuiButton(100 + TileBuildMarker.F_PROJECTION, bx, y + 88, 76, 20, ""));
        foundation = addButton(new GuiButton(100 + TileBuildMarker.F_FOUNDATION, bx + 78, y + 88, 76, 20, ""));
        pause = addButton(new GuiButton(100 + TileBuildMarker.F_PAUSE, bx, y + 110, 76, 20, ""));
        reset = addButton(new GuiButton(100 + TileBuildMarker.F_RESET, bx + 78, y + 110, 76, 20, I18n.format("gui.helpfulvillagers.quarry.reset")));
        eject = addButton(new GuiButton(100 + TileBuildMarker.F_EJECT, left + 8, top + 18 + ROW + 4, 146, 20, I18n.format("gui.helpfulvillagers.build.eject")));
        refreshButtons(te);
    }

    private int pendingOr(int field, int v) {
        return pending.getOrDefault(field, v);
    }

    private Slider add(Slider s) {
        buttonList.add(s);
        return s;
    }

    private void refreshButtons(TileBuildMarker te) {
        boolean locked = te.started && !te.finished;
        for (GuiButton b : geometry) b.enabled = !locked;
        if (turn != null) turn.displayString = I18n.format("gui.helpfulvillagers.build.turn", te.turns * 90);
        if (mirror != null) mirror.displayString = I18n.format(te.mirror ? "gui.helpfulvillagers.build.mirror_on" : "gui.helpfulvillagers.build.mirror_off");
        projection.displayString = I18n.format(te.projection ? "gui.helpfulvillagers.build.proj_on" : "gui.helpfulvillagers.build.proj_off");
        foundation.displayString = I18n.format(te.foundation ? "gui.helpfulvillagers.build.found_on" : "gui.helpfulvillagers.build.found_off");
        foundation.enabled = !te.isPathMode();
        pause.displayString = I18n.format(te.paused ? "gui.helpfulvillagers.quarry.paused" : "gui.helpfulvillagers.quarry.working");
        eject.visible = !te.schema.isEmpty();
        eject.enabled = !locked;
    }

    @Override
    public void updateScreen() {
        TileBuildMarker te = te();
        if (te == null || mc.player.getDistanceSq(pos) > 64) {
            mc.displayGuiScreen(null);
            return;
        }
        boolean dragging = false;
        for (GuiButton b : buttonList) if (b instanceof GuiSlider && ((GuiSlider) b).dragging) dragging = true;
        if (!dragging && ((te.started && !te.finished) != lastLocked || te.isPathMode() != lastPath)) initGui();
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
        for (Map.Entry<Integer, Integer> e : pending.entrySet()) Net.channel.sendToServer(new MsgBuildField(pos, e.getKey(), e.getValue(), ""));
        pending.clear();
    }

    @Override
    protected void actionPerformed(GuiButton b) throws IOException {
        if (b.id >= 100) Net.channel.sendToServer(new MsgBuildField(pos, b.id - 100, 0, ""));
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) throws IOException {
        super.mouseClicked(mouseX, mouseY, button);
        TileBuildMarker te = te();
        if (te == null || button != 0) return;
        int lx = left + 8, ly = top + 18;
        if (mouseX >= lx && mouseX < lx + 146 && mouseY >= ly && mouseY < ly + ROW * ROWS) {
            int i = scroll + (mouseY - ly) / ROW;
            if (i >= 0 && i < entries.size() && !(te.started && !te.finished) && te.schema.isEmpty()) {
                Net.channel.sendToServer(new MsgBuildField(pos, TileBuildMarker.F_SELECT, 0, entries.get(i).id));
                mc.getSoundHandler().playSound(net.minecraft.client.audio.PositionedSoundRecord.getMasterRecord(
                        net.minecraft.init.SoundEvents.UI_BUTTON_CLICK, 1.0F));
            }
        }
    }

    @Override
    public void handleMouseInput() throws IOException {
        super.handleMouseInput();
        int d = Mouse.getEventDWheel();
        if (d != 0) scroll = Math.max(0, Math.min(Math.max(0, entries.size() - ROWS), scroll + (d > 0 ? -1 : 1)));
    }

    @Override
    public void onGuiClosed() {
        flush();
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private String entryName(BlueprintStore.Info e) {
        String k = BlueprintStore.displayKey(e.id, e.name);
        String n = e.id.startsWith("hv:") || e.id.equals(BlueprintStore.PATH) ? I18n.format(k) : k;
        return e.sx > 0 ? n + " §7" + e.sx + "x" + e.sz : n;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        TileBuildMarker te = te();
        if (te == null) return;
        drawRect(left - 1, top - 1, left + W + 1, top + H + 1, 0xFF101010);
        drawRect(left, top, left + W, top + H, 0xFF3A3A3A);
        drawRect(left + 2, top + 2, left + W - 2, top + 16, 0xFF2A2A2A);
        drawCenteredString(fontRenderer, I18n.format("gui.helpfulvillagers.build.title"), left + W / 2, top + 5, 0xA0D0FF);

        // list
        int lx = left + 8, ly = top + 18;
        drawRect(lx - 1, ly - 1, lx + 147, ly + ROW * ROWS + 1, 0xFF1A1A1A);
        boolean locked = te.started && !te.finished;
        String active = te.activeId();
        if (!te.schema.isEmpty()) {
            String n = te.schema.hasTagCompound() ? te.schema.getTagCompound().getString("BpName") : "?";
            drawRect(lx, ly, lx + 146, ly + ROW, 0xFF30506A);
            drawString(fontRenderer, fontRenderer.trimStringToWidth(I18n.format("gui.helpfulvillagers.build.schema", n), 142), lx + 2, ly + 2, 0xFFFFFF);
        } else {
            for (int r = 0; r < ROWS; r++) {
                int i = scroll + r;
                if (i >= entries.size()) break;
                BlueprintStore.Info e = entries.get(i);
                int ry = ly + r * ROW;
                boolean sel = e.id.equals(active);
                boolean hover = mouseX >= lx && mouseX < lx + 146 && mouseY >= ry && mouseY < ry + ROW;
                if (sel) drawRect(lx, ry, lx + 146, ry + ROW, 0xFF30506A);
                else if (hover && !locked) drawRect(lx, ry, lx + 146, ry + ROW, 0xFF2A2F38);
                drawString(fontRenderer, fontRenderer.trimStringToWidth(entryName(e), 142), lx + 2, ry + 2, locked && !sel ? 0x808080 : 0xFFFFFF);
            }
            if (entries.size() > ROWS) {
                int bar = Math.max(8, ROW * ROWS * ROWS / entries.size());
                int by = ly + (ROW * ROWS - bar) * scroll / Math.max(1, entries.size() - ROWS);
                drawRect(lx + 144, by, lx + 146, by + bar, 0xFF8090A0);
            }
        }
        super.drawScreen(mouseX, mouseY, partialTicks);

        // status
        int x = left + W - 162, y = top + 18 + 134;
        String size = "";
        if (te.isPathMode()) size = I18n.format("gui.helpfulvillagers.build.path_info", te.pathLength, te.pathWidth);
        else {
            Blueprint bp = ClientBlueprints.get(active);
            if (bp != null) {
                Blueprint.Placement pl = te.placement();
                if (pl != null) size = I18n.format("gui.helpfulvillagers.build.size", pl.size.getX(), pl.size.getY(), pl.size.getZ(), bp.countNonAir());
            } else size = I18n.format("gui.helpfulvillagers.build.loading");
        }
        drawString(fontRenderer, size, x, y, 0xC0C0C0);
        y += 11;
        String state;
        if (te.finished) state = I18n.format("gui.helpfulvillagers.build.state_done");
        else if (te.paused) state = I18n.format("gui.helpfulvillagers.quarry.state_paused");
        else if (te.total < 0) state = I18n.format("gui.helpfulvillagers.build.state_waiting");
        else {
            int pct = te.total <= 0 ? 0 : te.done * 100 / te.total;
            String ph = te.phase < 0 ? "-" : I18n.format("gui.helpfulvillagers.build.phase." + te.phase);
            state = I18n.format("gui.helpfulvillagers.build.state", pct, te.done, te.total, ph);
        }
        drawString(fontRenderer, fontRenderer.trimStringToWidth(state, 156), x, y, 0xFFFFFF);
        y += 11;
        String names = te.workerNames.isEmpty() ? I18n.format("gui.helpfulvillagers.quarry.nobody") : String.join(", ", te.workerNames);
        for (String line : fontRenderer.listFormattedStringToWidth(I18n.format("gui.helpfulvillagers.build.workers", te.workerNames.size()) + " " + names, 156)) {
            if (y > top + H - 50) break;
            drawString(fontRenderer, line, x, y, 0xA0E0A0);
            y += 10;
        }
        // missing materials
        int my = top + H - 40;
        if (!te.missing.isEmpty()) {
            drawString(fontRenderer, I18n.format("gui.helpfulvillagers.build.missing"), left + 8, my - 10, 0xFF9070);
            RenderHelper.enableGUIStandardItemLighting();
            GlStateManager.enableDepth();
            int ix = left + 8;
            ItemStack hovered = ItemStack.EMPTY;
            for (ItemStack s : te.missing) {
                ItemStack show = s.copy();
                show.setCount(1);
                itemRender.renderItemAndEffectIntoGUI(show, ix, my);
                String c = s.getCount() > 1 ? String.valueOf(s.getCount()) : null;
                itemRender.renderItemOverlayIntoGUI(fontRenderer, show, ix, my, c);
                if (mouseX >= ix && mouseX < ix + 16 && mouseY >= my && mouseY < my + 16) hovered = s;
                ix += 20;
                if (ix > left + W - 20) break;
            }
            RenderHelper.disableStandardItemLighting();
            if (!hovered.isEmpty()) renderToolTip(hovered, mouseX, mouseY);
        }
        if (!te.note.isEmpty()) drawString(fontRenderer, I18n.format("gui.helpfulvillagers.build.note." + te.note), left + 8, top + H - 22, 0xFF8060);
        drawString(fontRenderer, I18n.format(locked ? "gui.helpfulvillagers.build.hint_locked" : "gui.helpfulvillagers.build.hint"), left + 8, top + H - 11, 0x909090);
    }
}
