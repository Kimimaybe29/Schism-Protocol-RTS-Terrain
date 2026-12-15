package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.SchismPictureInPicture;
import dev.exocutor.tandem.SchismPipRendererAccess;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class SchismPipRendererMixin implements SchismPipRendererAccess {
    @Shadow @Final @Mutable private Camera mainCamera;
    @Shadow @Final @Mutable private Lightmap lightmap;
    @Shadow @Final @Mutable private FogRenderer fogRenderer;

    @Override public Camera schism$pipCamera(Camera selected) {
        Camera previous = mainCamera;
        mainCamera = selected;
        return previous;
    }

    @Override public Lightmap schism$pipLightmap(Lightmap selected) {
        Lightmap previous = lightmap;
        lightmap = selected;
        return previous;
    }

    @Override public FogRenderer schism$pipFog(FogRenderer selected) {
        FogRenderer previous = fogRenderer;
        fogRenderer = selected;
        return previous;
    }

    @Override @Invoker("extractOptions")
    public abstract void schism$pipExtractOptions();

    @Inject(method = "extract", at = @At("HEAD"))
    private void schism$previewBeforeActiveExtract(DeltaTracker delta, boolean rendering, CallbackInfo ci) {
        if (rendering) SchismPictureInPicture.capture((GameRenderer) (Object) this, delta);
    }

    @Inject(method = "extract", at = @At("TAIL"))
    private void schism$drawPinnedInset(DeltaTracker delta, boolean rendering, CallbackInfo ci) {
        if (rendering) SchismPictureInPicture.drawPinnedHud((GameRenderer) (Object) this);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void schism$closePictureInPicture(CallbackInfo ci) {
        SchismPictureInPicture.close();
    }
}
