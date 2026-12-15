package dev.exocutor.tandem;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.Lightmap;

public interface SchismPipRendererAccess {
    Camera schism$pipCamera(Camera selected);
    Lightmap schism$pipLightmap(Lightmap selected);
    void schism$pipExtractOptions();
}
