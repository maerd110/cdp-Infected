package com.cdp.infected.client.mixin;

import com.cdp.codpattern.app.match.model.ModeDescriptor;
import com.cdp.codpattern.client.gui.screen.match.ModeSelectButton;
import com.cdp.infected.InfectedMod;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ModeSelectButton.class, remap = false)
abstract class ModeSelectButtonMixin {
    @Inject(method = "<init>(Lnet/minecraft/client/gui/navigation/ScreenRectangle;Lcom/cdp/codpattern/app/match/model/ModeDescriptor;ILnet/minecraft/client/gui/components/Button$OnPress;)V",
            at = @At("RETURN"), require = 0)
    private void cdpInfected$localizeWarning(ScreenRectangle rectangle, ModeDescriptor descriptor, int color,
                                            Button.OnPress press, CallbackInfo callback) {
        if (!InfectedMod.TYPE.equals(descriptor.gameType())) return;
        var button = (ModeSelectButton) (Object) this;
        var name = Component.translatable("mode.cdp_infected.name");
        if (button.getMessage().getString().equals(name.getString())) {
            button.setMessage(name.append(" ").append(Component.literal("⚠").withStyle(ChatFormatting.GOLD))
                    .append(" ").append(Component.translatable("mode.cdp_infected.warning")));
        }
    }

    // CDP 0.9.3b clamps its label scale to 1 before fitting text in this row.
    @ModifyVariable(method = "drawLabels", at = @At("STORE"), index = 11, require = 0)
    private float cdpInfected$fitWarning(float scale, GuiGraphics gui, ScreenRectangle rectangle, float highlight) {
        var button = (ModeSelectButton) (Object) this;
        if (!InfectedMod.TYPE.equals(button.descriptor().gameType())) return scale;
        var font = Minecraft.getInstance().font;
        int padding = rectangle.width() < 125 ? 5 : 10;
        int available = Math.max(1, rectangle.width() - padding * 2 - font.width("›") - 8);
        return Math.min(scale, available / (float) Math.max(1, font.width(button.getMessage())));
    }
}
