package dev.exocutor.tandem;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.fog.FogRenderer;

public interface SchismPipRendererAccess {
    Camera schism$pipCamera(Camera selected);
    Lightmap schism$pipLightmap(Lightmap selected);
    FogRenderer schism$pipFog(FogRenderer selected);
    void schism$pipExtractOptions();
}
