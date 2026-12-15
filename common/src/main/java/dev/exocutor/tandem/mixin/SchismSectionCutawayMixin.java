package dev.exocutor.tandem.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.exocutor.tandem.SchismBorrowedView;
import dev.exocutor.tandem.SchismPictureInPicture;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
abstract class SchismSectionCutawayMixin {
    // Both vanilla CPU/direct and indirect terrain drawing build their draw groups here.
    // Filtering the group's input avoids changing renderer visibility, any chunk or any mesh.
    @WrapOperation(method = "extractSectionDrawGroups", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections:Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> schism$cutawayDrawGroups(
            LevelRenderer renderer, Operation<ObjectArrayList<RenderSection>> original) {
        ObjectArrayList<RenderSection> visible = original.call(renderer);
        if (SchismPictureInPicture.isCapturing()) return visible;
        var cutaway = SchismBorrowedView.cutawayFor(renderer);
        if (cutaway == null && !Tandem.inBackground()) cutaway = SchismataRts.nativeCutaway(renderer);
        if (cutaway == null) return visible;

        ObjectArrayList<RenderSection> kept = null;
        int omitted = 0;
        for (int i = 0; i < visible.size(); i++) {
            RenderSection section = visible.get(i);
            if (cutaway.hidesSection(section.getRenderOrigin())) {
                if (kept == null) {
                    kept = new ObjectArrayList<>(visible.size() - 1);
                    if (i != 0) kept.addAll(visible.subList(0, i));
                }
                omitted++;
            } else if (kept != null) kept.add(section);
        }
        if (kept == null) return visible;
        SchismBorrowedView.recordSectionOmissions(omitted);
        return kept;
    }
}
