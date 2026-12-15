package dev.exocutor.tandem.schismata.blueprint;

import java.io.IOException;
import net.minecraft.client.Minecraft;

/** Only an explicitly named local file is read. No server or portal is contacted. */
public final class SchismBlueprintSelection {
    private static BlueprintBridge.Blueprint current;

    private SchismBlueprintSelection() {}

    public static BlueprintBridge.Blueprint current() { return current; }

    public static void load(Minecraft client, String name) throws IOException {
        if (client.level == null) throw new IOException("Join a world first");
        current = BlueprintBridge.readSelected(client.gameDirectory.toPath(), name, client.level.registryAccess());
    }
}
