package dev.exocutor.tandem;

import net.minecraft.client.User;

/** The user selected for this one managed login, set before its Hello packet. */
public interface HandshakeIdentity {
    void tandem$setAuthenticatedUser(User user);
}
