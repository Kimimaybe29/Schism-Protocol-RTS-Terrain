package dev.exocutor.tandem.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.exocutor.tandem.SchismRangeRender;
import dev.exocutor.tandem.SchismPictureInPicture;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
abstract class SchismRangeExtractorMixin {
    @Shadow @Final private LevelRenderState levelRenderState;

    @WrapOperation(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientChunkCache;flipUpdateTrackingSets()V"))
    private void schism$preserveSourceChunkEvents(ClientChunkCache cache, Operation<Void> original) {
        if (!SchismRangeRender.substituteChunkEvents((LevelExtractor)(Object)this, cache,
                levelRenderState.chunkLoadingRenderState)) original.call(cache);
    }

    @WrapOperation(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections()Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> schism$compileRangeSections(
            LevelRenderer renderer, Operation<ObjectArrayList<RenderSection>> original) {
        var sections = original.call(renderer);
        LevelExtractor extractor = (LevelExtractor)(Object)this;
        if (SchismPictureInPicture.isCapturing())
            return SchismPictureInPicture.caveSectionsToCompile(extractor, renderer, sections);
        return SchismRangeRender.sectionsToCompile(extractor, sections);
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("TAIL"))
    private void schism$forwardPhysicalEdit(int x, int y, int z, boolean player, CallbackInfo ci) {
        SchismRangeRender.forwardSectionDirty((LevelExtractor)(Object)this, x, y, z);
    }
}
