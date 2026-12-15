package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.SchismBorrowedView;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
abstract class SchismataCameraMixin {
    @Shadow private boolean detached;
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    // Before the camera builds the frame frustum and projection; neither player
    // coordinates nor Minecraft's active session are written.
    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void schismata$overhead(float partialTick, CallbackInfo ci) {
        var pose = schismata$pose();
        if (pose == null) return;
        detached = true;
        setRotation(pose.yaw(), pose.pitch());
        setPosition(pose.position());
    }

    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void schismata$tacticalFieldOfView(float partialTick, CallbackInfoReturnable<Float> cir) {
        var pose = schismata$pose();
        if (pose != null && Float.isFinite(pose.fov()) && pose.fov() > 0) cir.setReturnValue(pose.fov());
    }

    @Unique
    private SchismataRts.CameraPose schismata$pose() {
        Camera camera = (Camera) (Object) this;
        var override = SchismBorrowedView.poseFor(camera);
        return override != null ? override : SchismataRts.cameraFor(camera);
    }
}
