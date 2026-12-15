package dev.exocutor.tandem;

import dev.exocutor.tandem.api.SchismRuntime.TaskInput;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;

/**
 * Stable per-session keyboard-shaped input object. Vanilla LocalPlayer processes the actual
 * movement, jump, collision and network updates. Buffers are never shared between players.
 */
final class SessionInput extends ClientInput {
    private TaskInput requested = TaskInput.IDLE;
    private long lastTick = Long.MIN_VALUE;
    private LocalPlayer ownedPlayer;
    private long consumedTicks;

    long consumedTicks() { return consumedTicks; }

    boolean offer(LocalPlayer player, TaskInput command, long expiresAt) {
        if (!player.isAlive()) return false;
        ownedPlayer = player;
        requested = command;
        lastTick = expiresAt;
        return true;
    }

    boolean loadForTick(LocalPlayer player, long tick) {
        if (ownedPlayer != player || tick > lastTick || !player.isAlive()) {
            reset();
            return false;
        }
        if (requested.yaw() != null) player.setYRot(requested.yaw());
        if (requested.pitch() != null) player.setXRot(requested.pitch());
        return true;
    }

    void reset() {
        requested = TaskInput.IDLE;
        ownedPlayer = null;
        lastTick = Long.MIN_VALUE;
        keyPresses = Input.EMPTY;
        moveVector = Vec2.ZERO;
    }

    @Override public void tick() {
        consumedTicks++;
        keyPresses = new Input(requested.forward(), requested.backward(), requested.left(), requested.right(),
            requested.jump(), requested.sneak(), requested.sprint());
        var movement = new Vec2(axis(requested.left(), requested.right()), axis(requested.forward(), requested.backward()));
        moveVector = movement.normalized();
    }

    private static float axis(boolean positive, boolean negative) {
        return positive == negative ? 0.0f : positive ? 1.0f : -1.0f;
    }
}
