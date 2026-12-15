package dev.exocutor.tandem.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.exocutor.tandem.SchismRangeRender;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
abstract class SchismSectionCutawayMixin {
    // Both direct and indirect vanilla terrain draw through this point. Ordinary/PiP
    // renderers return their original visibility list; only a matching variant is supplemented.
    @WrapOperation(method = "extractSectionDrawGroups", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections:Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> schism$cutawayDrawGroups(
            LevelRenderer renderer, Operation<ObjectArrayList<RenderSection>> original) {
        return SchismRangeRender.sectionsToDraw(renderer, original.call(renderer));
    }
}
