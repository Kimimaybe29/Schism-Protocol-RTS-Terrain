package dev.exocutor.tandem.mixin;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class SchismataHandMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void schismata$hideDisconnectedHand(CameraRenderState camera, PlayerRenderState player,
            GpuTextureView output, CallbackInfo ci) {
        if (SchismataRts.isActive()) ci.cancel();
    }
}
