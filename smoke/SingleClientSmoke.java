package schism.smoke;

import com.mojang.blaze3d.platform.InputConstants;
import dev.exocutor.tandem.Session;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.SchismPictureInPicture;
import dev.exocutor.tandem.schismata.SchismataOrders;
import dev.exocutor.tandem.schismata.ui.SchismataRtsScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;


import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class SingleClientSmoke implements FabricClientGameTest {
    final Path signals = Path.of(System.getProperty("schism.smoke.signals"));

    @Override
    public void runTest(ClientGameTestContext context) {
        try {
            test(context);
        } catch (Throwable error) {
            publish("failed", error.toString());
            throw error;
        }
    }

    private void test(ClientGameTestContext c) {
        String endpoint = "127.0.0.1:" + Integer.getInteger("schism.smoke.port");
        var server = new ServerData("Schism isolated test", endpoint, ServerData.Type.OTHER);
        for (String name : new String[]{"SchismataOne", "SchismataTwo", "SchismataView"}) {
            int count = c.computeOnClient(mc -> Tandem.sessions().size()) + 1;
            c.runOnClient(mc -> Tandem.connect(Tandem.offline(name), ProfileKeyPairManager.EMPTY_KEY_MANAGER, server));
            c.waitFor(mc -> {
                if (mc.gui.screen() instanceof DisconnectedScreen) {
                    throw new AssertionError("Connection rejected for " + name);
                }
                return Tandem.sessions().size() == count && Tandem.sessions().stream().allMatch(Session::ready)
                        && mc.gui.screen() == null;
            }, 1600);
            System.out.println("[SCHISM SMOKE] Connected " + name + " from same Minecraft client");
        }
        Session a = c.computeOnClient(mc -> Tandem.sessions().get(0));
        Session b = c.computeOnClient(mc -> Tandem.sessions().get(1));
        Session observer = c.computeOnClient(mc -> Tandem.sessions().get(2));
        publish("joined", "three");
        c.waitFor(mc -> Files.exists(signals.resolve("placed"))
                && Math.abs(a.player.getY() - 184) < 0.2 && Math.abs(b.player.getY() - 184) < 0.2
                && a.player.onGround() && b.player.onGround(), 1000);

        c.runOnClient(mc -> SchismPictureInPicture.setTarget(a.id));
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.waitFor(mc -> SchismPictureInPicture.hasImage(a.id) && SchismPictureInPicture.capturedFrames() >= 4, 180);
        c.waitTicks(20);
        screenshot(c, "schismata-rts-before-orders");
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            screen.mouseClicked(new MouseButtonEvent(12, 61, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), false);
            if (!screen.selected().equals(java.util.Set.of(a.id))) throw new AssertionError("Roster selection failed");
            int width = mc.getWindow().getGuiScaledWidth();
            int height = mc.getWindow().getGuiScaledHeight();
            for (int y = 34; y < height - 34; y += 4) {
                for (int x = Math.clamp(width / 3, 110, 183) + 6; x < width - 4; x += 4) {
                    BlockPos target = screen.pointedBlock(x, y);
                    if (target == null || target.getY() != 184) continue;
                    screen.mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0)), false);
                    if (!SchismataOrders.status(a.id).startsWith("Queued: Move")) {
                        throw new AssertionError("RTS click did not queue a move");
                    }
                    SchismataOrders.stop(a.id);
                    System.out.println("[SCHISM SMOKE] RTS roster selected one player, right click queued an actual block: " + target);
                    return;
                }
            }
            throw new AssertionError("RTS camera did not point to any fixture floor block");
        });
        var goalA = new BlockPos(20, 184, 3);
        var goalB = new BlockPos(23, 184, -3);
        var ore = new BlockPos(22, 184, 3);
        c.runOnClient(mc -> {
            if (!SchismataOrders.move(a.id, goalA, false) || !SchismataOrders.mine(a.id, ore, true)
                    || !SchismataOrders.move(b.id, goalB, false)) {
                throw new AssertionError("Orders rejected: " + SchismataOrders.status(a.id) + "; " + SchismataOrders.status(b.id));
            }
        });
        try {
            c.waitFor(mc -> a.player.getX() > 1.5 && b.player.getX() > 1.5, 600);
            screenshot(c, "schismata-rts-live-orders");
            c.runOnClient(mc -> {
                if (!dev.exocutor.tandem.api.SchismRuntime.select(a.id)) throw new AssertionError("Manual takeover failed");
            });
            c.waitFor(mc -> mc.player == a.player && SchismataOrders.status(a.id).startsWith("Paused"), 100);
            c.waitTicks(12);
            var paused = c.computeOnClient(mc -> a.player.position());
            c.waitTicks(12);
            c.runOnClient(mc -> {
                if (a.player.position().distanceTo(paused) > 0.45) throw new AssertionError("Paused role kept taking AI input");
                if (!dev.exocutor.tandem.api.SchismRuntime.select(observer.id)) throw new AssertionError("Return to observer failed");
                System.out.println("[SCHISM SMOKE] Manual takeover paused A; returning to observer resumes its pending queue");
            });
            c.getInput().pressKey(InputConstants.KEY_R);
            c.waitForScreen(SchismataRtsScreen.class);
            c.waitFor(mc -> SchismataOrders.status(a.id).startsWith("Block removed")
                    && SchismataOrders.status(b.id).startsWith("Arrived"), 1200);
        } catch (Throwable failure) {
            c.runOnClient(mc -> System.out.println("[SCHISM SMOKE] A " + a.player.position() + " "
                    + SchismataOrders.status(a.id) + "; B " + b.player.position() + " "
                    + SchismataOrders.status(b.id) + "; PiP frames " + SchismPictureInPicture.capturedFrames()));
            throw failure;
        }
        c.runOnClient(mc -> {
            var seenA = observer.level.getEntity(a.player.getId());
            var seenB = observer.level.getEntity(b.player.getId());
            if (seenA == null || seenB == null || seenA.getX() < 19.5 || seenB.getX() < 22.5) {
                throw new AssertionError("The independent observer did not see both arrivals");
            }
            System.out.println("[SCHISM SMOKE] Independent observer A=" + seenA.position() + " B=" + seenB.position());
        });
        publish("verify-server", "query before handoff");
        c.waitFor(mc -> Files.exists(signals.resolve("verified-server")), 250);
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null && SchismPictureInPicture.hasImage(a.id), 120);
        screenshot(c, "schismata-pinned-hud");
        // Real Tandem switch key; the same Minecraft object must present the new player.
        c.getInput().pressKey(InputConstants.KEY_Z);
        c.waitFor(mc -> mc.player == a.player && mc.getCameraEntity() == a.player
                && !SchismPictureInPicture.hasImage(a.id), 100);
        c.getInput().pressKey(InputConstants.KEY_Z);
        c.waitFor(mc -> mc.player == b.player && mc.getCameraEntity() == b.player
                && SchismPictureInPicture.hasImage(a.id), 150);
        c.getInput().pressKey(InputConstants.KEY_F6);
        c.waitForScreen(dev.exocutor.tandem.ui.SwitchScreen.class);
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 60);
        System.out.println("[SCHISM SMOKE] One client: RTS, concurrent movement, queued mining, observer, Z camera handoff");
        c.runOnClient(mc -> mc.disconnect(new net.minecraft.client.gui.screens.TitleScreen(), false));
        c.waitFor(mc -> mc.level == null && Tandem.sessions().isEmpty(), 100);
        publish("done", "true");
    }

    private void screenshot(ClientGameTestContext c, String name) {
        Path actual = c.takeScreenshot(name);
        try {
            Files.copy(actual, signals.resolve(name + ".png"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private void publish(String key, String text) {
        try {
            Files.writeString(signals.resolve(key), text);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
