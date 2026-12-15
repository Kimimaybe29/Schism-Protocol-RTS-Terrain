package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.schismata.SchismataBuilding;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe vanilla acknowledgments from the actual worker's play connection; never modify packets or state. */
@Mixin(ClientLevel.class)
abstract class SchismataBuildingUpdateMixin implements SchismataBuilding.PredictionAccess {
    @Shadow @Final private BlockStatePredictionHandler blockStatePredictionHandler;

    @Override
    public int schismata$predictionSequence() {
        return blockStatePredictionHandler.currentSequence();
    }

    @Inject(method = "setServerVerifiedBlockState", at = @At("TAIL"))
    private void schismata$verifiedState(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
        SchismataBuilding.serverState((ClientLevel) (Object) this, pos, state);
    }

    @Inject(method = "handleBlockChangedAck", at = @At("TAIL"))
    private void schismata$placementAck(int sequence, CallbackInfo ci) {
        SchismataBuilding.serverAck((ClientLevel) (Object) this, sequence);
    }
}
