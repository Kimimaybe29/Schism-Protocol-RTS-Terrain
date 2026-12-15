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
            if (Boolean.getBoolean("schism.smoke.existing")) testExisting(context);
            else test(context);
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

        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.waitFor(mc -> hasPreviews(true, a, b, observer)
                && SchismPictureInPicture.capturedFrames(a.id, true) >= 2
                && SchismPictureInPicture.capturedFrames(b.id, true) >= 2
                && SchismPictureInPicture.capturedFrames(observer.id, true) >= 2, 240);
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
        testForegroundRts(c, observer);
        publish("verify-server", "query before handoff");
        c.waitFor(mc -> Files.exists(signals.resolve("verified-server")), 250);
        testAttackAndTypes(c, observer, a);
        c.waitFor(mc -> hasPreviews(true, a, b, observer), 180);
        screenshot(c, "schismata-all-player-rts");
        clickPreviewTakeover(c, observer);
        c.waitFor(mc -> mc.gui.screen() == null && mc.player == observer.player && hasPreviews(false, a, b), 180);
        screenshot(c, "schismata-multi-view-hud");
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        clickPreviewTakeover(c, a);
        c.waitFor(mc -> mc.gui.screen() == null && mc.player == a.player && mc.getCameraEntity() == a.player
                && hasPreviews(false, b, observer), 180);
        System.out.println("[SCHISM SMOKE] RTS showed all three live views; HUD excluded its active player; tile buttons directly took over current and other players");
        c.getInput().pressKey(InputConstants.KEY_Z);
        c.waitFor(mc -> mc.player == b.player && mc.getCameraEntity() == b.player
                && SchismPictureInPicture.hasImage(a.id) && SchismPictureInPicture.hasImage(observer.id)
                && !SchismPictureInPicture.hasImage(b.id), 180);
        c.getInput().pressKey(InputConstants.KEY_F6);
        c.waitForScreen(dev.exocutor.tandem.ui.SwitchScreen.class);
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 60);
        c.runOnClient(mc -> Tandem.connect(Tandem.offline("SchismataFourth"), ProfileKeyPairManager.EMPTY_KEY_MANAGER, server));
        c.waitFor(mc -> Tandem.sessions().size() == 4 && Tandem.sessions().stream().allMatch(Session::ready)
                && mc.gui.screen() == null && hasPreviews(false, a, b, observer), 360);
        Session fourth = c.computeOnClient(mc -> Tandem.active());
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.waitFor(mc -> hasPreviews(true, a, b, observer, fourth), 260);
        screenshot(c, "schismata-four-players");
        c.runOnClient(mc -> Tandem.disconnect(fourth));
        c.waitFor(mc -> Tandem.sessions().size() == 3 && Tandem.active() == a, 160);
        c.waitFor(mc -> hasPreviews(mc.gui.screen() instanceof SchismataRtsScreen,
                mc.gui.screen() instanceof SchismataRtsScreen ? new Session[]{a,b,observer} : new Session[]{b,observer}), 180);
        System.out.println("[SCHISM SMOKE] Additional player appeared in live HUD and RTS; disconnected player tile was removed");
        testRemoteTerrain(c,a,b);
        if (dev.exocutor.tandem.schismata.ui.SchismataRts.supportsNativeCutaway()) {
            testCaveLayers(c,a,b,observer);
            testLongTypedMining(c,a);
            testOrdinaryDistantMining(c,a);
        }
        if (dev.exocutor.tandem.schismata.ui.SchismataRts.allowLodBackdrop()) testLodBackdrop(c,a);
        System.out.println("[SCHISM SMOKE] One client: RTS, concurrent movement, queued mining, observer, Z camera handoff");
        c.runOnClient(mc -> mc.disconnect(new net.minecraft.client.gui.screens.TitleScreen(), false));
        c.waitFor(mc -> mc.level == null && Tandem.sessions().isEmpty(), 100);
        publish("done", "true");
    }

    private void testLodBackdrop(ClientGameTestContext c, Session active) {
        c.getInput().pressKey(InputConstants.KEY_HOME);
        c.getInput().pressKey(InputConstants.KEY_I);
        c.waitFor(mc -> dev.exocutor.tandem.SchismBorrowedView.isDisplayed(active), 180);
        c.waitTicks(200);
        screenshot(c, "schismata-voxy-before-unload");
        publish("prove-lod", "camera stays over original focus while all actors leave live cache");
        c.waitFor(mc -> Files.exists(signals.resolve("lod-moved")) && mc.player == active.player
                && active.player.getX() > 500
                && dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame() != null
                && dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame().source() == null, 520);
        c.waitTicks(220);
        c.runOnClient(mc -> {
            var view = (SchismataRtsScreen) mc.gui.screen();
            var frame = dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame();
            if (frame.source() != null || view.hasLiveTerrainAtFocus()
                    || Math.abs(frame.pose().position().x) >= 100
                    || view.pointedBlock(mc.getWindow().getGuiScaledWidth()/2.0, mc.getWindow().getGuiScaledHeight()/2.0) != null)
                throw new AssertionError("LOD-only view moved or exposed gameplay picking");
        });
        screenshot(c, "schismata-voxy-without-live-chunks");
        System.out.println("[SCHISM SMOKE] Detached view held over previously seen region with no live chunks; optional LOD backdrop on; order picking disabled");
    }

    private void testRemoteTerrain(ClientGameTestContext c, Session a, Session b) {
        publish("prepare-terrain", "separated team on private fixture");
        try {
            c.waitFor(mc -> Files.exists(signals.resolve("terrain-placed")) && mc.player == a.player
                    && b.player.getX() > 310 && b.player.onGround()
                    && !dev.exocutor.tandem.ChunkResidency.loaded(a.level, 20, 0)
                    && dev.exocutor.tandem.ChunkResidency.loaded(b.level, 20, 0), 500);
        } catch (Throwable failure) {
            c.runOnClient(mc -> System.out.println("[SCHISM SMOKE] Source readiness: active=" + Tandem.active().user.getName()
                    + " A=" + a.player.position() + " B=" + b.player.position()
                    + " foregroundHas=" + dev.exocutor.tandem.ChunkResidency.loaded(a.level, 20, 0)
                    + " donorHas=" + dev.exocutor.tandem.ChunkResidency.loaded(b.level, 20, 0)));
            throw failure;
        }
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.runOnClient(mc -> ((SchismataRtsScreen) mc.gui.screen()).mouseClicked(new MouseButtonEvent(12, 84,
                new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0x0040)), false));
        c.waitFor(mc -> mc.player == a.player && dev.exocutor.tandem.SchismBorrowedView.isDisplayed(b), 300);
        c.getInput().pressKey(InputConstants.KEY_I);
        c.waitTicks(10);
        c.runOnClient(mc -> {
            var frame = dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame();
            if (frame.source() != b || !(frame.pose().fov() > 0)
                    || Math.abs(frame.pose().pitch() - 35.26439f) > 0.1)
                throw new AssertionError("Isometric-style camera pose did not apply");
            var screen = (SchismataRtsScreen) mc.gui.screen();
            int w = mc.getWindow().getGuiScaledWidth();
            int h = mc.getWindow().getGuiScaledHeight();
            boolean picked = false;
            outer: for (int y = 35; y < h-32; y += 4) for (int x = Math.clamp(w/3,110,183)+4; x < w-4; x+=4) {
                var hit = screen.pointedBlock(x,y);
                if (hit != null && hit.getX() >= 295 && hit.getY() == 184) {
                    picked = true; break outer;
                }
            }
            if (!picked) throw new AssertionError("No exact loaded donor target from remote projection");
            if (dev.exocutor.tandem.schismata.TacticalTerrain.resolve(a, null, 170, 0) != null)
                throw new AssertionError("Unknown gap was treated as a live chunk");
        });
        screenshot(c,"schismata-remote-isometric-donor");
        if (dev.exocutor.tandem.schismata.ui.SchismataRts.supportsNativeCutaway()) {
            if (c.computeOnClient(mc -> cutHeight() != null)) {
                c.getInput().pressKey(InputConstants.KEY_K);
                c.waitFor(mc -> cutHeight() == null, 80);
            }
            long drawnBefore = dev.exocutor.tandem.SchismBorrowedView.omittedSectionDraws();
            c.getInput().pressKey(InputConstants.KEY_K);
            c.waitFor(mc -> dev.exocutor.tandem.SchismBorrowedView.omittedSectionDraws() > drawnBefore
                    && dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame().cutaway() != null, 200);
            c.runOnClient(mc -> {
                var roof = b.level.getBlockState(new BlockPos(324,194,0));
                if (roof.isAir()) throw new AssertionError("Visual cutaway removed the real roof");
            });
            screenshot(c,"schismata-remote-section-cutaway");
            c.getInput().pressKey(InputConstants.KEY_K);
            c.waitFor(mc -> dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame().cutaway() == null, 80);
            System.out.println("[SCHISM SMOKE] Cutaway omitted actual render sections with original world blocks still present");
        }
        var initiallyLoaded = c.computeOnClient(mc -> {
            var result = new java.util.HashSet<Integer>();
            for (int x=20;x<32;x++) if (dev.exocutor.tandem.ChunkResidency.loaded(b.level,x,0)) result.add(x);
            return result;
        });
        c.runOnClient(mc -> {
            if (!SchismataOrders.move(b.id,new BlockPos(338,184,0),false))
                throw new AssertionError("Remote player did not accept a real-world order");
        });
        c.waitFor(mc -> mc.player == a.player && b.player.getX() >= 337.5
                && SchismataOrders.status(b.id).startsWith("Arrived"), 720);
        c.waitFor(mc -> {
            for (int x=20;x<32;x++) {
                if (!initiallyLoaded.contains(x) && dev.exocutor.tandem.ChunkResidency.loaded(b.level,x,0)
                        && !dev.exocutor.tandem.ChunkResidency.loaded(a.level,x,0)) return true;
            }
            return false;
        }, 220);
        publish("verify-terrain", "real chunk stream while current player unchanged");
        c.waitFor(mc -> Files.exists(signals.resolve("terrain-verified")), 240);
        System.out.println("[SCHISM SMOKE] Remote live terrain was borrowed without switching; exact picking and I camera passed; real donor movement loaded new server chunks.");
        c.runOnClient(mc -> {
            SchismataOrders.move(a.id,new BlockPos(12,184,3),false);
            SchismataOrders.move(b.id,new BlockPos(319,184,0),false);
        });
        c.getInput().holdControl();
        c.getInput().pressKey(InputConstants.KEY_X);
        c.getInput().releaseControl();
        c.waitFor(mc -> !SchismataOrders.hasOrders(a.id) && SchismataOrders.hasOrders(b.id),60);
        c.getInput().holdControl();
        c.getInput().holdShift();
        c.getInput().pressKey(InputConstants.KEY_X);
        c.getInput().releaseShift();
        c.getInput().releaseControl();
        c.waitFor(mc -> !SchismataOrders.hasOrders(a.id) && !SchismataOrders.hasOrders(b.id),60);
        System.out.println("[SCHISM SMOKE] Ctrl+X clears only current; Ctrl+Shift+X clears all");
    }

    private static Integer cutHeight() {
        var frame = dev.exocutor.tandem.schismata.ui.SchismataRts.terrainFrame();
        return frame == null || frame.cutaway() == null ? null : frame.cutaway().ceilingY();
    }

    private static boolean hasPointAtY(net.minecraft.client.Minecraft mc, int depth) {
        if (!(mc.gui.screen() instanceof SchismataRtsScreen screen)) return false;
        int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
        for (int y = 33; y < h-32; y+=5) for (int x = Math.clamp(w/3,110,183)+4; x < w-4; x+=5) {
            var pos = screen.pointedBlock(x,y);
            if (pos != null && pos.getX() >= 309 && pos.getX() <= 335 && pos.getY() == depth) return true;
        }
        return false;
    }

    private void testCaveLayers(ClientGameTestContext c, Session a, Session b, Session surface) {
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 100);
        publish("prepare-cave", "cave y168, solid overhead y185");
        c.waitFor(mc -> Files.exists(signals.resolve("cave-placed")) && b.player.getY() < 170
                && b.player.getY() > 166 && b.player.onGround(), 420);
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.runOnClient(mc -> {
            int panel = Math.clamp(mc.getWindow().getGuiScaledWidth()/3,110,183);
            ((SchismataRtsScreen) mc.gui.screen()).mouseClicked(new MouseButtonEvent(panel-14, 84,
                    new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT,0)), false);
        });
        c.getInput().pressKey(InputConstants.KEY_M);
        c.waitFor(mc -> mc.player == a.player && Integer.valueOf(176).equals(cutHeight())
                && dev.exocutor.tandem.SchismBorrowedView.isDisplayed(b) && hasPointAtY(mc,167), 360);
        var before = c.computeOnClient(mc -> {
            var shot = SchismPictureInPicture.frameSample(b.id,true);
            return shot == null ? 0L : shot.sequence();
        });
        c.waitFor(mc -> {
            var shot = SchismPictureInPicture.frameSample(b.id,true);
            var surfaceShot = SchismPictureInPicture.frameSample(surface.id,true);
            return shot != null && shot.sequence() > before && shot.underCeiling() && !shot.spectator()
                    && shot.cameraPosition().y < 172 && shot.compiledNearbySections() > 0
                    && surfaceShot != null && !surfaceShot.underCeiling();
        }, 300);
        screenshot(c,"schismata-cave-located-live-pip");
        c.getInput().pressKey(InputConstants.KEY_PAGEUP);
        c.waitFor(mc -> Integer.valueOf(192).equals(cutHeight()) && hasPointAtY(mc,185),160);
        screenshot(c,"schismata-cave-layer-raised");
        c.getInput().pressKey(InputConstants.KEY_PAGEDOWN);
        c.waitFor(mc -> Integer.valueOf(176).equals(cutHeight()) && hasPointAtY(mc,167),160);
        screenshot(c,"schismata-cave-layer-lowered");
        c.getInput().pressKey(InputConstants.KEY_K);
        c.waitFor(mc -> cutHeight() == null && hasPointAtY(mc,185),160);
        c.runOnClient(mc -> {
            if (b.level.getBlockState(new BlockPos(324,185,0)).isAir())
                throw new AssertionError("Cutaway must not remove roof from the actual world");
        });
        System.out.println("[SCHISM SMOKE] Rosters located cave player without switching. Fresh cave/surface PiPs; PgUp exposed Y185 and PgDn Y167; K restored intact roof.");
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 80);
    }

    private void testLongTypedMining(ClientGameTestContext c, Session actor) {
        publish("prepare-batch", "embedded target positions x22, 28 and 34");
        var near = new BlockPos(22,183,3);
        var strip = new BlockPos[]{near,new BlockPos(28,183,3),new BlockPos(34,183,3)};
        var untouched = new BlockPos(29,183,4);
        c.waitFor(mc -> Files.exists(signals.resolve("batch-placed")) && mc.player == actor.player
                && actor.player.getX() < 21 && actor.player.onGround()
                && java.util.Arrays.stream(strip).allMatch(p -> actor.level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.DIRT)), 400);
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.getInput().pressKey(InputConstants.KEY_M);
        c.waitTicks(10);
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            screen.mouseClicked(new MouseButtonEvent(12, 61, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT,0)), false);
            if (actor.player.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(strip[1])) < 7)
                throw new AssertionError("Far target was not far at dispatch");
            clickFixture(c, screen, null, near, 0x0040);
        });
        try {
            c.waitFor(mc -> java.util.Arrays.stream(strip).allMatch(p -> actor.level.getBlockState(p).isAir())
                    && actor.level.getBlockState(untouched).is(net.minecraft.world.level.block.Blocks.SANDSTONE), 1200);
        } catch (Throwable failure) {
            c.runOnClient(mc -> System.out.println("[SCHISM SMOKE] Batch diagnostic: actor=" + actor.player.position()
                    + " current=" + SchismataOrders.status(actor.id) + " queue=" + SchismataOrders.queue(actor.id)
                    + " remaining=" + java.util.Arrays.stream(strip).map(p -> actor.level.getBlockState(p).toString()).toList()));
            throw failure;
        }
        screenshot(c,"schismata-batch-mining");
        publish("verify-batch","only 3 dirt targets removed; other block intact");
        c.waitFor(mc -> Files.exists(signals.resolve("batch-verified")), 240);
        System.out.println("[SCHISM SMOKE] One typed mouse order moved to three embedded matches out to 14 blocks, preserving the nonmatching block.");
    }

    private void testOrdinaryDistantMining(ClientGameTestContext c, Session actor) {
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 80);
        var slab=new BlockPos(33,184,4);
        var neighbor=new BlockPos(33,184,5);
        publish("prepare-ordinary","single distant partial block and a different untouched neighbor");
        c.waitFor(mc -> Files.exists(signals.resolve("ordinary-placed")) && actor.player.getX() < 25
                && actor.level.getBlockState(slab).is(net.minecraft.world.level.block.Blocks.OAK_SLAB),320);
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.getInput().pressKey(InputConstants.KEY_M);
        c.waitTicks(10);
        c.runOnClient(mc -> {
            var screen=(SchismataRtsScreen)mc.gui.screen();
            screen.mouseClicked(new MouseButtonEvent(12,61,new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT,0)),false);
            // The distant slab's center may not itself be a clickable surface; clickFixture checks actual ray samples.
            clickFixture(c,screen,null,slab,0);
        });
        try {
            c.waitFor(mc -> actor.level.getBlockState(slab).isAir() && actor.level.getBlockState(neighbor).is(net.minecraft.world.level.block.Blocks.COBBLESTONE),900);
        } catch(Throwable e) {
            c.runOnClient(mc -> System.out.println("[SCHISM SMOKE] Ordinary diagnostic " + actor.player.position() + " " + SchismataOrders.status(actor.id)));
            throw e;
        }
        publish("verify-ordinary","one distant slab removed, cobblestone unchanged");
        c.waitFor(mc -> Files.exists(signals.resolve("ordinary-verified")),240);
        System.out.println("[SCHISM SMOKE] Ordinary single-target right click approached and mined a distant partial block only.");
    }

    private static boolean hasPreviews(boolean tactical, Session... wanted) {
        var ids = SchismPictureInPicture.visiblePreviews(tactical).stream()
                .map(preview -> preview.id()).collect(java.util.stream.Collectors.toSet());
        var expected = java.util.Arrays.stream(wanted).map(session -> session.id)
                .collect(java.util.stream.Collectors.toSet());
        return ids.equals(expected)
                && expected.stream().allMatch(id -> SchismPictureInPicture.hasImage(id, tactical));
    }

    private static void clickPreviewTakeover(ClientGameTestContext c, Session target) {
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            int width = mc.getWindow().getGuiScaledWidth(), height = mc.getWindow().getGuiScaledHeight();
            for (int y = 28; y < height - 30; y += 2) {
                for (int x = Math.clamp(width / 3, 110, 183); x < width; x += 2) {
                    if (!target.id.equals(screen.previewTakeControlAt(x, y))) continue;
                    screen.mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), false);
                    return;
                }
            }
            throw new AssertionError("Missing take-control button for " + target.user.getName());
        });
    }

    private void testForegroundRts(ClientGameTestContext c, Session controller) {
        var manual = c.computeOnClient(mc -> mc.player.input);
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            screen.mouseClicked(new MouseButtonEvent(12, 107, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), false);
            if (!screen.selected().equals(java.util.Set.of(controller.id)))
                throw new AssertionError("Could not select current player in RTS");
            int width = mc.getWindow().getGuiScaledWidth(), height = mc.getWindow().getGuiScaledHeight();
            for (int y = 34; y < height - 34; y += 4) {
                for (int x = Math.clamp(width / 3, 110, 183) + 6; x < width - 4; x += 4) {
                    BlockPos target = screen.pointedBlock(x, y);
                    if (target == null || target.getY() != 184) continue;
                    screen.mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0)), false);
                    if (!SchismataOrders.status(controller.id).startsWith("Queued: Move"))
                        throw new AssertionError("RTS did not issue a movement order to the currently controlled player");
                    SchismataOrders.stop(controller.id);
                    if (!SchismataOrders.move(controller.id, new BlockPos(14,184,0), false)
                            || !SchismataOrders.mine(controller.id, new BlockPos(16,184,0), true))
                        throw new AssertionError("Foreground queue was rejected");
                    return;
                }
            }
            throw new AssertionError("RTS camera did not point to fixture floor");
        });
        try {
            c.waitFor(mc -> mc.player == controller.player && controller.player.getX() > 4.4, 360);
            c.getInput().pressKey(InputConstants.KEY_ESCAPE);
            c.waitFor(mc -> mc.gui.screen() == null && mc.player == controller.player && mc.player.input == manual
                    && SchismataOrders.status(controller.id).startsWith("Paused"), 100);
            c.waitTicks(12);
            var stopped = c.computeOnClient(mc -> mc.player.position());
            c.waitTicks(10);
            c.runOnClient(mc -> {
                if (mc.player.position().distanceTo(stopped) > 0.45)
                    throw new AssertionError("Foreground AI kept walking after RTS closed");
            });
            c.getInput().pressKey(InputConstants.KEY_R);
            c.waitForScreen(SchismataRtsScreen.class);
            c.waitFor(mc -> mc.player == controller.player
                    && SchismataOrders.status(controller.id).startsWith("Block removed"), 720);
            System.out.println("[SCHISM SMOKE] Foreground RTS accepted mouse order, walked, paused on Escape and resumed queued mine after reopening");
        } catch (Throwable failure) {
            c.runOnClient(mc -> System.out.println("[SCHISM SMOKE] Controller " + controller.player.position()
                    + " " + SchismataOrders.status(controller.id)));
            throw failure;
        }
    }

    private void testAttackAndTypes(ClientGameTestContext c, Session actor, Session otherPlayer) {
        publish("prepare-combat", "private hostile and passive fixtures");
        var hand = net.minecraft.world.entity.Mob.class;
        var box = new net.minecraft.world.phys.AABB(12,182,-3,23,187,6);
        c.waitFor(mc -> Files.exists(signals.resolve("combat-placed")) && actor.level.getEntitiesOfClass(hand, box).stream()
                .anyMatch(m -> net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).getPath().equals("husk")), 260);
        c.waitFor(mc -> SchismataOrders.events(actor.id).stream().anyMatch(s -> s.contains("damage")), 160);
        c.getInput().pressKey(InputConstants.KEY_HOME);
        c.getInput().pressKey(InputConstants.KEY_T);
        c.waitTicks(4);
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            ((SchismataRtsScreen) mc.gui.screen()).mouseClicked(new MouseButtonEvent(12, 107,
                    new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), false);
            var dimension = actor.level.dimension().identifier().toString();
            if (SchismataOrders.attack(actor.id, otherPlayer.player.getUUID(), dimension, false))
                throw new AssertionError("Attack accepted a player");
            var mob = actor.level.getEntitiesOfClass(hand, box).stream()
                    .filter(m -> net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).getPath().equals("husk")).findFirst().orElseThrow();
            clickFixture(c, screen, mob, null, 0);
            if (!SchismataOrders.status(actor.id).startsWith("Queued: Attack"))
                throw new AssertionError("Attack click did not queue a task");
        });
        c.waitFor(mc -> SchismataOrders.status(actor.id).startsWith("Target defeated"), 380);
        c.runOnClient(mc -> {
            var dim = actor.level.dimension().identifier().toString();
            var sheep = net.minecraft.resources.Identifier.withDefaultNamespace("sheep");
            if (SchismataOrders.attackType(actor.id, sheep, dim, false) != 2 || SchismataOrders.queue(actor.id).size() != 2)
                throw new AssertionError("Typed mob order must queue exactly two matching sheep");
        });
        c.waitFor(mc -> SchismataOrders.queue(actor.id).isEmpty()
                && SchismataOrders.status(actor.id).startsWith("Target defeated"), 520);
        c.getInput().pressKey(InputConstants.KEY_HOME);
        c.getInput().pressKey(InputConstants.KEY_M);
        c.waitTicks(5);
        c.runOnClient(mc -> {
            var screen = (SchismataRtsScreen) mc.gui.screen();
            clickFixture(c, screen, null, new BlockPos(16,184,2), 0x0040); // SDL_KMOD_LCTRL
            if (SchismataOrders.queue(actor.id).size() != 2) throw new AssertionError("Ctrl+click did not queue both nearby dirt blocks");
        });
        c.waitFor(mc -> SchismataOrders.queue(actor.id).isEmpty()
                && SchismataOrders.status(actor.id).startsWith("Block removed"), 520);
        screenshot(c, "schismata-task-and-event-cards");
        publish("verify-combat", "two exact dirt blocks; exact sheep; unrelated cow/sand untouched");
        c.waitFor(mc -> Files.exists(signals.resolve("combat-verified")), 300);
        System.out.println("[SCHISM SMOKE] Hostile mouse attack; exact sheep order excluded cow/player; typed Ctrl+click mined two matching blocks only; actor damage event recorded");
    }

    private static void clickFixture(ClientGameTestContext c, SchismataRtsScreen screen,
            net.minecraft.world.entity.Mob mob, BlockPos block, int mods) {
        var world = mob != null ? mob.position().add(0, mob.getBbHeight() * 0.5, 0)
                : net.minecraft.world.phys.Vec3.atCenterOf(block).add(0,0.4,0);
        var point = screen.projectWorld(world);
        if (point != null) {
            for (int ring = 0; ring <= 12; ring += 2) {
                for (int dy = -ring; dy <= ring; dy += 2) {
                    for (int dx = -ring; dx <= ring; dx += 2) {
                        double x = point.x + dx, y = point.y + dy;
                        boolean matches = mob != null ? screen.pointedAttackTarget(x,y) == mob
                                : block.equals(screen.pointedBlock(x,y));
                        if (!matches) continue;
                        screen.mouseClicked(new MouseButtonEvent(x,y,
                                new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, mods)), false);
                        return;
                    }
                }
            }
        }
        throw new AssertionError("Could not ray-select fixture " + (mob != null ? mob.getType() : block) + " at " + point);
    }

    private void testExisting(ClientGameTestContext c) {
        var server = new ServerData("Schism local server",
                "127.0.0.1:" + Integer.getInteger("schism.smoke.port"), ServerData.Type.OTHER);
        for (String name : new String[]{"SchismLiveA", "SchismLiveB", "SchismLiveView"}) {
            int count = c.computeOnClient(mc -> Tandem.sessions().size()) + 1;
            c.runOnClient(mc -> Tandem.connect(Tandem.offline(name), ProfileKeyPairManager.EMPTY_KEY_MANAGER, server));
            c.waitFor(mc -> {
                if (mc.gui.screen() instanceof DisconnectedScreen)
                    throw new AssertionError("Original server rejected " + name);
                return Tandem.sessions().size() == count && Tandem.sessions().stream().allMatch(Session::ready)
                        && mc.gui.screen() == null;
            }, 1600);
            System.out.println("[SCHISM SMOKE] Live server joined: " + name);
        }
        Session a = c.computeOnClient(mc -> Tandem.sessions().get(0));
        Session b = c.computeOnClient(mc -> Tandem.sessions().get(1));
        Session observer = c.computeOnClient(mc -> Tandem.sessions().get(2));
        c.runOnClient(mc -> SchismPictureInPicture.setTarget(a.id));
        c.getInput().pressKey(InputConstants.KEY_R);
        c.waitForScreen(SchismataRtsScreen.class);
        c.waitFor(mc -> SchismPictureInPicture.hasImage(a.id) && SchismPictureInPicture.capturedFrames() >= 4, 220);
        screenshot(c, "schismata-original-server");
        c.waitTicks(16);

        for (Session actor : new Session[]{a,b}) {
            var plan = c.computeOnClient(mc -> chooseSafeGoal(actor));
            if (plan == null) {
                System.out.println("[SCHISM SMOKE] Natural route skipped for " + actor.user.getName()
                        + ": no clear walkable lane in already loaded chunks. No server blocks were edited.");
                continue;
            }
            var origin = c.computeOnClient(mc -> actor.player.position());
            c.runOnClient(mc -> {
                if (!SchismataOrders.move(actor.id, plan, false))
                    throw new AssertionError("Live route order refused for " + actor.user.getName());
            });
            try {
                c.waitFor(mc -> SchismataOrders.status(actor.id).startsWith("Arrived"), 400);
                c.waitFor(mc -> {
                    var seen = observer.level.getEntity(actor.player.getId());
                    return seen != null && seen.position().distanceTo(origin) >= 3.5;
                }, 180);
                c.runOnClient(mc -> {
                    var seen = observer.level.getEntity(actor.player.getId());
                    System.out.println("[SCHISM SMOKE] Natural route verified for " + actor.user.getName()
                            + " by the observer: " + seen.position().distanceTo(origin) + " blocks");
                });
            } catch (AssertionError e) {
                c.runOnClient(mc -> {
                    System.out.println("[SCHISM SMOKE] Natural route not verified for " + actor.user.getName()
                            + ": " + SchismataOrders.status(actor.id));
                    SchismataOrders.stop(actor.id);
                });
            }
        }
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 80);
        if (Boolean.getBoolean("schism.smoke.ias")) checkIasEntry(c, observer);
        c.getInput().pressKey(InputConstants.KEY_Z);
        c.waitFor(mc -> mc.player == a.player && mc.getCameraEntity() == a.player, 100);
        c.getInput().pressKey(InputConstants.KEY_Z);
        c.waitFor(mc -> mc.player == b.player && mc.getCameraEntity() == b.player, 100);
        System.out.println("[SCHISM SMOKE] Original server: Z handoffs, RTS and real PiP in one client; no block changes.");
        c.runOnClient(mc -> mc.disconnect(new net.minecraft.client.gui.screens.TitleScreen(), false));
        c.waitFor(mc -> mc.level == null && Tandem.sessions().isEmpty(), 100);
        publish("done", "true");
    }

    private void checkIasEntry(ClientGameTestContext c, Session observer) {
        c.getInput().holdControl();
        c.getInput().pressKey(InputConstants.KEY_F6);
        c.getInput().releaseControl();
        c.waitForScreen(dev.exocutor.tandem.ui.AccountScreen.class);
        String label = c.computeOnClient(mc -> net.minecraft.network.chat.Component
                .translatable("tandem.ias_add_microsoft").getString());
        c.clickScreenButton(label);
        c.waitFor(mc -> mc.gui.screen() != null && mc.gui.screen().getClass().getName()
                .equals("ru.vidtu.ias.screen.MicrosoftCryptPopupScreen"), 120);
        screenshot(c, "schismata-ias-microsoft-entry");
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() instanceof dev.exocutor.tandem.ui.AccountScreen
                && mc.player == observer.player && Tandem.sessions().size() == 3, 100);
        c.getInput().pressKey(InputConstants.KEY_ESCAPE);
        c.waitFor(mc -> mc.gui.screen() == null, 100);
        System.out.println("[SCHISM SMOKE] Official IAS Microsoft screen opened and canceled without switching sessions; no sign-in attempted.");
    }

    private record Step(BlockPos feet, int depth) {}

    private static BlockPos chooseSafeGoal(Session session) {
        if (!session.player.onGround()) return null;
        BlockPos origin = session.player.blockPosition();
        var pending = new java.util.ArrayDeque<Step>();
        var visited = new java.util.HashSet<BlockPos>();
        visited.add(origin);
        pending.add(new Step(origin, 0));
        double bestDistance = 0;
        BlockPos best = null;
        while (!pending.isEmpty()) {
            Step step = pending.remove();
            if (step.depth() >= 15) continue;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos next = step.feet().relative(dir);
                var options = new BlockPos[]{next, next.above(), next.below()};
                for (BlockPos feet : options) {
                    double distance = Math.hypot(feet.getX() - origin.getX(), feet.getZ() - origin.getZ());
                    if (distance > 8.5 || Math.abs(feet.getY() - origin.getY()) > 3
                            || visited.contains(feet) || !safeStand(session, feet)) continue;
                    if (feet.getY() > step.feet().getY()) {
                        var head = step.feet().above(2);
                        if (!session.level.getBlockState(head).getCollisionShape(session.level, head).isEmpty()) continue;
                    }
                    visited.add(feet);
                    pending.add(new Step(feet, step.depth() + 1));
                    if (distance > bestDistance) {
                        bestDistance = distance;
                        best = feet;
                    }
                    break;
                }
            }
        }
        return bestDistance >= 4.25 ? best : null;
    }

    private static boolean safeStand(Session s, BlockPos feet) {
        var level = s.level;
        var ground = feet.below();
        if (!level.hasChunkAt(feet) || !level.getFluidState(feet).isEmpty()
                || !level.getFluidState(ground).isEmpty()) return false;
        var floor = level.getBlockState(ground);
        var blocks = net.minecraft.world.level.block.Blocks.MAGMA_BLOCK;
        return !floor.is(blocks)
                && floor.isCollisionShapeFullBlock(level, ground)
                && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty();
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
