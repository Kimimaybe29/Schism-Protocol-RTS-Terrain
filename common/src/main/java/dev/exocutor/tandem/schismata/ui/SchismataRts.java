package dev.exocutor.tandem.schismata.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.SchismPictureInPicture;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** Single-client entry point. A tactical view changes only the render camera, not a player. */
public final class SchismataRts {
    public static final KeyMapping TOGGLE_KEY = new KeyMapping("key.schismata.rts", InputConstants.KEY_R,
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("schismata", "controls")));

    private SchismataRts() { }

    public static boolean toggle(Minecraft client, int action, KeyEvent event) {
        if (action != InputConstants.PRESS || !TOGGLE_KEY.matches(event)) return false;
        if (client.gui.screen() instanceof SchismataRtsScreen screen) {
            screen.onClose();
            return true;
        }
        if (client.gui.screen() != null || client.player == null || client.level == null) return false;
        Tandem.trackCurrent();
        client.gui.setScreen(new SchismataRtsScreen(client));
        return true;
    }

    /** Suppression applies exclusively to the live front-world tactical screen. */
    public static boolean isActive() {
        Minecraft client = Minecraft.getInstance();
        return client != null && client.player != null && client.level != null && !Tandem.inBackground()
                && client.gui.screen() instanceof SchismataRtsScreen screen && screen.isWorldCurrent();
    }

    public static CameraPose cameraFor(Camera camera) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.mainCamera() != camera
                || SchismPictureInPicture.isCapturing() || !isActive())
            return null;
        return ((SchismataRtsScreen)client.gui.screen()).cameraPose();
    }

    public record CameraPose(Vec3 position, float yaw, float pitch) { }
}
