package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.schismata.ui.SchismataRts;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
abstract class SchismataCrosshairMixin {
    @Inject(method = "extractCrosshair", at = @At("HEAD"), cancellable = true)
    private void schismata$hideVanillaReticle(GuiGraphicsExtractor gui, DeltaTracker delta, CallbackInfo ci) {
        if (SchismataRts.isActive()) ci.cancel();
    }
}
