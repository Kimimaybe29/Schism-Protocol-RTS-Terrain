package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.schismata.ui.SchismataRts;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class SchismataCameraMixin {
    @Shadow private boolean detached;
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    // Before the camera builds the frame frustum and projection; neither player
    // coordinates nor Minecraft's active session are written.
    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void schismata$overhead(float partialTick, CallbackInfo ci) {
        var pose = SchismataRts.cameraFor((Camera)(Object)this);
        if (pose == null) return;
        detached = true;
        setRotation(pose.yaw(), pose.pitch());
        setPosition(pose.position());
    }
}
