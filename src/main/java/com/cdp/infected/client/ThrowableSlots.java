package com.cdp.infected.client;

import com.cdp.codpattern.client.gui.overlay.TdmHudOverlay;
import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.lang.reflect.Method;

/** Both builds expose the inventory. Only the extended host exports the slot renderer. */
final class ThrowableSlots {
    private static final Method RENDER = renderer();
    private static final int[] ORDER = {ThrowableInventoryService.SLOT_TWO, ThrowableInventoryService.SLOT_ONE};

    private static Method renderer() {
        try {
            return TdmHudOverlay.class.getMethod("renderSharedThrowableSlots", GuiGraphics.class,
                    Font.class, int.class, int.class);
        } catch (NoSuchMethodException original) { return null; }
    }

    static void draw(TdmHudOverlay hud, GuiGraphics gui, Font font, int width, int height) {
        if (RENDER != null) {
            try { RENDER.invoke(hud, gui, font, width, height); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException("Shared throwable HUD", error); }
            return;
        }
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        int x = width - 24;
        int y = Math.max(0, height - 88);
        for (int slot : ORDER) {
            var stack = ThrowableInventoryService.getDisplayStack(player, slot);
            if (stack.isEmpty()) continue;
            gui.renderItem(stack, x, y);
            gui.renderItemDecorations(font, stack, x, y);
            x -= 22;
        }
    }
}
