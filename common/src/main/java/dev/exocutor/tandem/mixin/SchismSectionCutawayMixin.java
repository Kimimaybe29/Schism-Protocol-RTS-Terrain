package dev.exocutor.tandem.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.exocutor.tandem.ChunkResidency;
import dev.exocutor.tandem.SchismBorrowedView;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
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
        if (omitted > 0) SchismBorrowedView.recordSectionOmissions(omitted);
        // Native occlusion treats the roof as present even when the draw pass hides it.
        // Supplement only nearby resident, in-frustum sections below the cut, in this draw list.
        // Never mutate vanilla visibility, graphics data, block physics or another view.
        var area = renderer.viewArea();
        var client = Minecraft.getInstance();
        var level = client.level;
        var frustum = client.gameRenderer.mainCamera().getCullFrustum();
        if (area == null || level == null || frustum == null) return kept == null ? visible : kept;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int sx = cutaway.centerChunkX() + dx, sz = cutaway.centerChunkZ() + dz;
                if (!ChunkResidency.loaded(level, sx, sz)) continue;
                for (int y = cutaway.ceilingY() - 16; y >= cutaway.ceilingY() - 48 && y >= level.getMinY(); y -= 16) {
                    var pos = new BlockPos(sx << 4, y, sz << 4);
                    var section = area.getRenderSectionAt(pos);
                    if (section == null || !section.getRenderOrigin().equals(pos)
                            || !frustum.isVisible(new AABB(pos.getX(), y, pos.getZ(), pos.getX()+16, y+16, pos.getZ()+16))) continue;
                    if (kept == null) kept = new ObjectArrayList<>(visible);
                    if (!kept.contains(section)) kept.add(section);
                }
            }
        }
        return kept == null ? visible : kept;
    }
}
