package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.SchismBorrowedView;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class SchismBorrowedViewMixin {
    @Inject(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V"))
    private void schism$prepareTacticalTerrain(DeltaTracker delta, boolean rendering, CallbackInfo ci) {
        SchismBorrowedView.prepare((GameRenderer) (Object) this, delta, rendering);
    }

    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
    private void schism$compositeTacticalTerrain(CallbackInfo ci) {
        SchismBorrowedView.composite((GameRenderer) (Object) this);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void schism$closeBorrowedTerrain(CallbackInfo ci) {
        SchismBorrowedView.close();
    }
}
