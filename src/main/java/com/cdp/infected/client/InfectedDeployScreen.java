package com.cdp.infected.client;

import com.cdp.codpattern.client.gui.GuiTextHelper;
import com.cdp.infected.InfectedDeployNetwork;
import com.cdp.infected.InfectedDeployNetwork.View;
import com.cdp.infected.InfectedDeployment.Action;
import com.cdp.infected.InfectedDeployment.Layer;
import com.cdp.infected.InfectedMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import static com.cdp.infected.InfectedDeployment.text;

public final class InfectedDeployScreen extends Screen {
    private View view;
    private EditBox name;
    private int left, top, panel;
    private long sentAt;

    private InfectedDeployScreen(View view) {
        super(text("title"));
        this.view = view;
    }

    public static void receive(View next, boolean open) {
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof InfectedDeployScreen editor) {
            if (next == null) { mc.setScreen(null); return; }
            editor.view = next;
            editor.sentAt = 0;
            editor.rebuildWidgets();
        } else if (next != null && open) {
            mc.setScreen(new InfectedDeployScreen(next));
        }
    }

    private boolean hasMap() { return !view.map().isEmpty(); }

    @Override protected void init() {
        panel = Math.min(320, width - 20);
        left = (width - panel) / 2;
        top = Math.max(3, (height - 178) / 2);
        int arrow = panel - 42;
        boolean pending = sentAt != 0;
        boolean edit = view.editable() && !pending;
        boolean marked = view.a() != null || view.b() != null;
        button(arrow, 25, 20, Component.literal("‹"), Action.PREVIOUS_MAP, !pending && !marked);
        button(arrow + 22, 25, 20, Component.literal("›"), Action.NEXT_MAP, !pending && !marked);
        if (hasMap()) {
            name = null;
            button(arrow - 58, 25, 54, text("new_map"), Action.NEW, !pending && !marked);
            int w = (panel - 6) / 3;
            button(0, 50, w, Layer.BOUNDS.label(), Action.BOUNDS, edit && view.layer() != Layer.BOUNDS);
            button(w + 3, 50, w, Layer.SURVIVORS.label().copy().append(" " + view.survivors()),
                    Action.SURVIVORS, edit && !marked && view.layer() != Layer.SURVIVORS);
            button(w * 2 + 6, 50, w, Layer.INFECTED.label().copy().append(" " + view.infected()),
                    Action.INFECTED, edit && !marked && view.layer() != Layer.INFECTED);
        } else {
            name = new EditBox(font, left, top + 25, arrow - 5, 20, text("map_name"));
            name.setMaxLength(100);
            name.setValue(view.name());
            name.setHint(text("map_name"));
            name.setEditable(!pending);
            addRenderableWidget(name);
        }
        int half = (panel - 4) / 2;
        if (view.layer() == Layer.BOUNDS) {
            button(0, 116, half, text(hasMap() ? "save_bounds" : "create"), Action.SAVE,
                    edit && view.a() != null && view.b() != null);
        } else {
            boolean stored = edit && view.point() != null;
            button(0, 116, 20, Component.literal("‹"), Action.PREVIOUS_POINT, stored);
            button(22, 116, 20, Component.literal("›"), Action.NEXT_POINT, stored);
            button(46, 116, half - 46, text("remove"), Action.REMOVE, stored);
        }
        button(half + 4, 116, half, text("refresh"), Action.REFRESH, !pending);
        addRenderableWidget(Button.builder(text("world"), ignored -> onClose()).bounds(left, top + 142, panel, 20).build());
    }

    private void button(int x, int y, int w, Component label, Action action, boolean enabled) {
        var button = Button.builder(Component.literal(GuiTextHelper.ellipsize(font, label.getString(), w - 7)),
                ignored -> send(action)).bounds(left + x, top + y, w, 20).build();
        button.active = enabled;
        addRenderableWidget(button);
    }

    private void send(Action action) {
        if (sentAt != 0) return;
        sentAt = System.currentTimeMillis();
        InfectedDeployNetwork.send(view.session(), action, name == null ? "" : name.getValue());
        if (name != null) view = withName(name.getValue());
        rebuildWidgets();
    }

    private View withName(String value) {
        return new View(view.session(), view.layer(), view.map(), value, view.a(), view.b(), view.savedA(), view.savedB(),
                view.survivors(), view.infected(), view.selected(), view.point(), view.editable(), view.status());
    }

    @Override public void tick() {
        if (name != null) name.tick();
        if (sentAt != 0 && System.currentTimeMillis() - sentAt > 8000) {
            sentAt = 0;
            rebuildWidgets();
        }
    }

    @Override public void onClose() {
        if (sentAt == 0 && name != null && !name.getValue().equals(view.name()))
            InfectedDeployNetwork.send(view.session(), Action.NAME, name.getValue());
        super.onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void render(GuiGraphics gui, int mouseX, int mouseY, float tick) {
        renderBackground(gui);
        gui.fill(left - 7, top - 6, left + panel + 7, top + 183, 0xF0161A22);
        gui.fill(left - 7, top - 6, left + panel + 7, top - 4, InfectedMod.RED);
        gui.drawString(font, title, left, top + 5, 0xFFF9F2F3);
        if (hasMap()) line(Component.literal(view.map()), gui, 31, panel - 104, 0xFFFFFFFF);
        if (view.layer() == Layer.BOUNDS) {
            line(text("bounds_help"), gui, 77, panel, 0xFFFFDADD);
            var a = view.a() == null ? view.savedA() : view.a();
            var b = view.b() == null ? view.savedB() : view.b();
            line(Component.literal("A  " + coordinates(a) + "     B  " + coordinates(b)), gui, 94, panel, 0xFFCED3DE);
        } else {
            line(text("point_help"), gui, 77, panel, 0xFFE3EDFF);
            Component point = view.point() == null ? text("no_points") : text("point", view.selected() + 1, coordinates(view.point()));
            line(point, gui, 94, panel, 0xFFCED3DE);
        }
        line(sentAt == 0 ? view.status() : text("waiting"), gui, 169, panel, 0xFFFFBFBF);
        super.render(gui, mouseX, mouseY, tick);
    }

    private void line(Component text, GuiGraphics gui, int y, int maxWidth, int color) {
        gui.drawString(font, GuiTextHelper.ellipsize(font, text.getString(), maxWidth), left, top + y, color, false);
    }

    private static String coordinates(BlockPos pos) { return pos == null ? "—" : pos.toShortString(); }
}
