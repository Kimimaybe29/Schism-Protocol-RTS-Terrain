package dev.exocutor.tandem.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.exocutor.tandem.Tandem;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
public class BackgroundPlayerMixin {
    // The camera stays with the foreground player. The other local players still
    // need to consume their own neutral input and report motion to their servers.
    @ModifyExpressionValue(method = {"applyInput", "sendPosition"}, require = 2, at = @At(
            value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isControlledCamera()Z"))
    private boolean tandem$updateBackgroundMovement(boolean controlsCamera) {
        return controlsCamera || Tandem.isBackgroundPlayer((LocalPlayer) (Object) this);
    }
}
