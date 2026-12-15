package dev.exocutor.tandem.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderTarget.class)
public interface SchismPipTargetAccess {
    @Accessor("colorTexture") void schism$pipColorTexture(GpuTexture texture);
    @Accessor("colorTextureView") void schism$pipColorView(GpuTextureView view);
    @Accessor("depthTexture") void schism$pipDepthTexture(GpuTexture texture);
    @Accessor("depthTextureView") void schism$pipDepthView(GpuTextureView view);
}
