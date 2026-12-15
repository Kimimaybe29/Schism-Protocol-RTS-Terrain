package dev.exocutor.tandem.mixin;

import dev.exocutor.tandem.HandshakeIdentity;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientHandshakePacketListenerImpl.class)
public class HandshakeMixin implements HandshakeIdentity {
    @Unique private volatile User tandem$loginIdentity;

    @Override public void tandem$setAuthenticatedUser(User user) {
        if (tandem$loginIdentity != null) throw new IllegalStateException("Handshake identity already fixed");
        tandem$loginIdentity = Objects.requireNonNull(user);
    }

    @Inject(method = "authenticateServer", at = @At("HEAD"), cancellable = true)
    private void tandem$closedSession(String serverId, CallbackInfoReturnable<Component> result) {
        if (tandem$loginIdentity != null && !((HandshakeAccess) this).tandem$connection().isConnected())
            result.setReturnValue(Component.translatable("connect.aborted"));
    }

    // Vanilla reads one UUID and one credential here, asynchronously. Use the same immutable User
    // for both, even if the foreground player changes or the connection index is cleared.
    @Redirect(method = "authenticateServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;getUser()Lnet/minecraft/client/User;"), require = 2)
    private User tandem$authIdentity(Minecraft mc) {
        User selected = tandem$loginIdentity;
        return selected == null ? mc.getUser() : selected;
    }
}
