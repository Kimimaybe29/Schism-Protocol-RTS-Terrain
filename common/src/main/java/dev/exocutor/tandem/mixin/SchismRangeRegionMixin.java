package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.SchismRangeRender;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RenderSectionRegion.class)
abstract class SchismRangeRegionMixin {
    @Unique private SchismRangeRender.Mask schism$rangeSnapshot;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void schism$attachRange(ClientLevel level, int x, int y, int z, SectionCopy[] sections, CallbackInfo ci) {
        schism$rangeSnapshot = SchismRangeRender.maskForRegion(level, x, y, z);
    }

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void schism$hideState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (schism$rangeSnapshot != null && schism$rangeSnapshot.shouldCull(pos))
            cir.setReturnValue(Blocks.AIR.defaultBlockState());
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void schism$hideFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        if (schism$rangeSnapshot != null && schism$rangeSnapshot.shouldCull(pos))
            cir.setReturnValue(Fluids.EMPTY.defaultFluidState());
    }

    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
    private void schism$hideBlockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> cir) {
        if (schism$rangeSnapshot != null && schism$rangeSnapshot.shouldCull(pos)) cir.setReturnValue(null);
    }
}
