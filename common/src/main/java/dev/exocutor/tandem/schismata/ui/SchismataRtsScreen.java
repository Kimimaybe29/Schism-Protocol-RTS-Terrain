package dev.exocutor.tandem.schismata.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.exocutor.tandem.SchismPictureInPicture;
import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.api.SchismRuntime;
import dev.exocutor.tandem.api.SchismRuntime.PlayerSnapshot;
import dev.exocutor.tandem.schismata.SchismataOrders;
import dev.exocutor.tandem.schismata.SchismataBuilding;
import dev.exocutor.tandem.schismata.SchismWorkPlans;
import dev.exocutor.tandem.schismata.blueprint.BlueprintBridge;
import dev.exocutor.tandem.schismata.blueprint.SchismBlueprintSelection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Mob;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

public final class SchismataRtsScreen extends Screen {
    static final int HEADER = 28, FOOTER = 31, ROSTER_TOP = 51, ROW = 23;
    private static final int MAX_TARGETS = 8;
    private final Minecraft owner;
    private final ClientLevel world;
    private final TacticalView tactical;
    private final Set<UUID> chosen = new LinkedHashSet<>();
    private final Set<Integer> keys = new HashSet<>();
    private List<PlayerSnapshot> roster = List.of();
    private boolean uiMade, mine, attack;
    private enum BlueprintMode { OFF, BUILD, REMOVE }
    private BlueprintMode blueprintMode = BlueprintMode.OFF;
    private List<SchismWorkPlans.Job> blueprintJobs = List.of();
    private int blueprintTurns;
    private BlockPos blueprintAnchor;
    private int first;
    private UUID lastRosterClick;
    private long lastRosterTap;
    private boolean selecting;
    private double dragX, dragY, dragToX, dragToY;
    private Component notice = Component.translatable("schismata.notice.ready");
    private BlockPos mark;
    private long markUntil;
    private long noticeUntil = 0;

    public SchismataRtsScreen(Minecraft client) {
        super(Component.translatable("schismata.title"));
        owner = client;
        world = client.level;
        tactical = new TacticalView(client);
    }

    @Override protected void init() {
        refresh();
        if (uiMade) return;
        uiMade = true;
        for (var unit : roster) if (unit.ready() && sameWorld(unit)) chosen.add(unit.id());
        if (chosen.isEmpty())
            roster.stream().filter(unit -> unit.selected() && unit.ready()).findFirst().ifPresent(unit -> chosen.add(unit.id()));
    }

    public Set<UUID> selected() { return Set.copyOf(chosen); }
    public boolean isWorldCurrent() { return world != null && owner.level == world && owner.player != null; }
    SchismataRts.TerrainFrame terrainFrame() {
        var source = tactical.source();
        return new SchismataRts.TerrainFrame(source == null ? null : source.session(), tactical.pose(source), tactical.cutaway());
    }

    Component terrainHint() {
        var frame = terrainFrame();
        if (frame.source() == null)
            return Component.translatable(SchismataRts.allowLodBackdrop()
                    ? "schismata.terrain.lod_only" : "schismata.terrain.none");
        if (frame.cutaway() != null && dev.exocutor.tandem.SchismBorrowedView.isDisplayed(frame.source()))
            return tactical.automaticCave()
                    ? Component.translatable("schismata.terrain.cave_focus", tactical.focusDepth(), frame.cutaway().ceilingY())
                    : Component.translatable("schismata.cutaway.status", frame.cutaway().ceilingY());
        if (frame.source() != Tandem.active())
            return Component.translatable(dev.exocutor.tandem.SchismBorrowedView.isDisplayed(frame.source())
                    ? "schismata.terrain.ally" : "schismata.terrain.wait", frame.source().user.getName());
        return null;
    }

    static boolean sameWorld(PlayerSnapshot unit) {
        var active = Tandem.active();
        return active != null && SchismRuntime.sameWorld(active.id, unit.id());
    }

    private void refresh() {
        roster = SchismRuntime.players();
        var live = new HashSet<UUID>();
        for (var unit : roster) live.add(unit.id());
        chosen.retainAll(live);
        first = Math.clamp(first, 0, Math.max(0, roster.size() - rows()));
    }

    @Override public void tick() {
        if (!isWorldCurrent()) { onClose(); return; }
        refresh();
        if (!owner.isWindowActive()) keys.clear();
        var s = held(InputConstants.KEY_D, InputConstants.KEY_RIGHT) - held(InputConstants.KEY_A, InputConstants.KEY_LEFT);
        var f = held(InputConstants.KEY_W, InputConstants.KEY_UP) - held(InputConstants.KEY_S, InputConstants.KEY_DOWN);
        if (s != 0 || f != 0) {
            double speed = .82 / Math.hypot(s, f);
            tactical.pan(s * speed, f * speed);
        }
        if (keys.contains(InputConstants.KEY_Q)) tactical.rotate(-4);
        if (keys.contains(InputConstants.KEY_E)) tactical.rotate(4);
    }

    private int held(int a, int b) { return keys.contains(a) || keys.contains(b) ? 1 : 0; }

    @Override public boolean keyPressed(KeyEvent e) {
        if (SchismataRts.TOGGLE_KEY.matches(e)) { onClose(); return true; }
        if (e.key() == InputConstants.KEY_A && e.hasControlDownWithQuirk()) {
            chosen.clear();
            for (var unit : roster) if (unit.ready() && sameWorld(unit)) chosen.add(unit.id());
            return true;
        }
        switch (e.key()) {
            case InputConstants.KEY_B -> { selectBlueprintMode(BlueprintMode.BUILD); return true; }
            case InputConstants.KEY_N -> { selectBlueprintMode(BlueprintMode.REMOVE); return true; }
            case InputConstants.KEY_V -> {
                if (blueprintMode == BlueprintMode.OFF) return super.keyPressed(e);
                blueprintTurns = (blueprintTurns + 1) & 3;
                if (blueprintAnchor != null) stageBlueprint(blueprintAnchor);
                return true;
            }
            case InputConstants.KEY_RETURN -> {
                if (blueprintMode == BlueprintMode.OFF || blueprintJobs.isEmpty()) return super.keyPressed(e);
                confirmBlueprint();
                return true;
            }
            case InputConstants.KEY_BACKSPACE -> {
                if (blueprintMode == BlueprintMode.OFF) return super.keyPressed(e);
                clearBlueprint();
                return true;
            }
            case InputConstants.KEY_M -> { selectBlueprintMode(BlueprintMode.OFF); mine = !mine; attack = false; return true; }
            case InputConstants.KEY_T -> { selectBlueprintMode(BlueprintMode.OFF); attack = !attack; mine = false; return true; }
            case InputConstants.KEY_X -> { stop(); return true; }
            case InputConstants.KEY_P -> { pin(); return true; }
            case InputConstants.KEY_HOME -> { tactical.recenter(); return true; }
            case InputConstants.KEY_K -> {
                if (!SchismataRts.supportsNativeCutaway()) say("schismata.cutaway.unavailable");
                else {
                    tactical.toggleCutaway();
                    if (tactical.cutaway() != null) say("schismata.cutaway.status", tactical.cutaway().ceilingY());
                    else say("schismata.cutaway.off");
                }
                return true;
            }
            case InputConstants.KEY_PAGEUP, InputConstants.KEY_PAGEDOWN,
                    InputConstants.KEY_LBRACKET, InputConstants.KEY_RBRACKET -> {
                stepLayer(e.key() == InputConstants.KEY_PAGEUP || e.key() == InputConstants.KEY_RBRACKET ? 1 : -1);
                return true;
            }
            case InputConstants.KEY_I -> {
                tactical.toggleIsometric();
                say(tactical.isometric() ? "schismata.camera.iso" : "schismata.camera.overhead");
                return true;
            }
            case InputConstants.KEY_W, InputConstants.KEY_A, InputConstants.KEY_S, InputConstants.KEY_D,
                    InputConstants.KEY_UP, InputConstants.KEY_LEFT, InputConstants.KEY_DOWN, InputConstants.KEY_RIGHT,
                    InputConstants.KEY_Q, InputConstants.KEY_E -> { keys.add(e.key()); return true; }
            default -> { return super.keyPressed(e); }
        }
    }

    private void stepLayer(int direction) {
        if (!SchismataRts.supportsNativeCutaway()) say("schismata.cutaway.unavailable");
        else if (tactical.changeCutaway(direction)) say("schismata.cutaway.status", tactical.cutaway().ceilingY());
        else say("schismata.terrain.none");
    }

    @Override public boolean keyReleased(KeyEvent e) {
        return keys.remove(e.key()) || super.keyReleased(e);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() {
        SchismRuntime.releaseForegroundAutomation(this);
        keys.clear();
        selecting = false;
    }

    @Override public void onClose() { owner.gui.setScreen(null); }

    @Override public void extractBackground(GuiGraphicsExtractor gui, int x, int y, float delta) {
        // Keep the actual running world visible and never introduce menu blur.
    }

    @Override public void extractRenderState(GuiGraphicsExtractor gui, int mx, int my, float delta) {
        if (!isWorldCurrent()) return;
        RtsOverlay.draw(this, gui, font, mx, my);
    }

    int panel() { return Math.clamp(width / 3, 110, 183); }
    int rows() { return Math.max(1, (height - ROSTER_TOP - FOOTER - 13) / ROW); }
    boolean locateColumn(double x) { return x >= panel() - 24 && x <= panel() - 3; }
    int w() { return width; }
    int h() { return height; }
    int firstRow() { return first; }
    List<PlayerSnapshot> roster() { return roster; }
    boolean mineMode() { return mine; }
    boolean attackMode() { return attack; }
    boolean chosen(UUID id) { return chosen.contains(id); }
    int selectedCount() { return chosen.size(); }
    int runnableCount() { return commanded().size(); }
    boolean marquee() { return selecting && Math.hypot(dragX - dragToX, dragY - dragToY) > 4; }
    double sx() { return dragX; }
    double sy() { return dragY; }
    double ex() { return dragToX; }
    double ey() { return dragToY; }
    BlockPos markedBlock() { return mark != null && System.nanoTime() < markUntil ? mark : null; }
    Component notice() { return System.nanoTime() < noticeUntil ? notice : null; }
    boolean canvas(double x, double y) { return x > panel() && x < width && y >= HEADER && y < height-FOOTER && !RtsOverlay.overInset(this,x,y); }

    Vec3 project(Vec3 v) { return tactical.screenPoint(v, width, height); }
    public Vec3 projectWorld(Vec3 v) { return project(v); }
    public Vec3 projectUnit(UUID id) {
        for (var unit : roster)
            if (unit.id().equals(id) && unit.ready() && sameWorld(unit)) return project(new Vec3(unit.x(), unit.y()+.85, unit.z()));
        return null;
    }
    public BlockPos pointedBlock(double x, double y) {
        if (attack || !canvas(x,y)) return null;
        var hit = tactical.point(x, y, width, height, mine);
        return hit == null ? null : mine ? hit.getBlockPos() : tactical.movementTarget(hit);
    }

    public Mob pointedAttackTarget(double x, double y) {
        return attack && canvas(x, y) ? tactical.pointedMob(x, y, width, height) : null;
    }

    public boolean hasLiveTerrainAtFocus() {
        var frame = terrainFrame();
        return frame.source() != null && dev.exocutor.tandem.SchismBorrowedView.isDisplayed(frame.source());
    }

    public SchismPictureInPicture.Tile previewTile(UUID id) {
        return RtsOverlay.previewTiles(this).stream().filter(tile -> id.equals(tile.preview().id())).findFirst().orElse(null);
    }

    public UUID previewTakeControlAt(double x, double y) { return RtsOverlay.takeControlAt(this, x, y); }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double x = event.x(), y = event.y();
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            UUID requestedPlayer = previewTakeControlAt(x, y);
            if (requestedPlayer != null) {
                if (SchismRuntime.select(requestedPlayer) && owner.gui.screen() == this) onClose();
                return true;
            }
            if (y < HEADER && x >= width - 30) { onClose(); return true; }
            if (y >= 6 && y < 22 && x >= width - 74 && x < width - 32) {
                stepLayer(x >= width - 52 ? 1 : -1);
                return true;
            }
            if (x <= panel() && y >= 30 && y < 48) {
                selectBlueprintMode(BlueprintMode.OFF);
                if (x < panel()/4.0) { mine = false; attack = false; }
                else if (x < panel()/2.0) { mine = true; attack = false; }
                else if (x < panel()*3.0/4) { mine = false; attack = true; }
                else stop();
                return true;
            }
            var unit = rowAt(x,y);
            if (unit != null) {
                if (event.hasControlDownWithQuirk() || owner.hasControlDown() || locateColumn(x)) {
                    if (unit.ready() && sameWorld(unit)) {
                        tactical.focus(unit.x(), unit.y(), unit.z());
                        if (tactical.automaticCave())
                            say("schismata.terrain.cave_located", unit.name(), tactical.focusDepth());
                        else say("schismata.terrain.focus", unit.name());
                    }
                    return true;
                }
                selectUnit(unit, event.hasShiftDown());
                long now = System.nanoTime();
                boolean repeated = doubleClick && unit.id().equals(lastRosterClick) && now - lastRosterTap < 500_000_000L;
                lastRosterClick = unit.id();
                lastRosterTap = now;
                if (repeated && !event.hasShiftDown() && !unit.selected() && unit.ready() && SchismRuntime.select(unit.id())) onClose();
                return true;
            }
            if (canvas(x,y)) {
                selecting = true;
                dragX = dragToX = x;
                dragY = dragToY = y;
                return true;
            }
        } else if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            var unit = rowAt(x,y);
            if (unit != null) { pin(unit); return true; }
            if (canvas(x,y)) {
                if (blueprintMode == BlueprintMode.OFF)
                    issue(x, y, event.hasShiftDown() || owner.hasShiftDown(), event.hasControlDownWithQuirk() || owner.hasControlDown());
                else {
                    var target = blueprintTarget(x,y);
                    if (target != null) stageBlueprint(target);
                    else say("schismata.blueprint.no_target");
                }
                return true;
            }
        }
        return event.button() == InputConstants.MOUSE_BUTTON_MIDDLE && canvas(x,y);
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && selecting) {
            dragToX = Math.clamp(event.x(), panel()+1, width);
            dragToY = Math.clamp(event.y(),HEADER,height-FOOTER);
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE && canvas(event.x(), event.y())) {
            tactical.pan(-dx * .15, dy * .15);
            return true;
        }
        return false;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT || !selecting) return false;
        selecting = false;
        dragToX = Math.clamp(event.x(), panel()+1, width);
        dragToY = Math.clamp(event.y(), HEADER, height-FOOTER);
        var found = new ArrayList<PlayerSnapshot>();
        double span = Math.hypot(dragX - dragToX, dragY - dragToY), nearest = 13;
        for (var unit : roster) {
            var p = projectUnit(unit.id());
            if (p == null || !canvas(p.x,p.y)) continue;
            if (span > 4 && p.x >= Math.min(dragX,dragToX) && p.x <= Math.max(dragX,dragToX)
                    && p.y >= Math.min(dragY,dragToY) && p.y <= Math.max(dragY,dragToY)) found.add(unit);
            if (span <= 4) {
                double d = Math.hypot(p.x-dragToX, p.y-dragToY);
                if (d < nearest) { nearest = d; found.clear(); found.add(unit); }
            }
        }
        if (!event.hasShiftDown()) chosen.clear();
        for (var unit : found) {
            if (event.hasShiftDown() && span <= 4 && chosen.contains(unit.id())) chosen.remove(unit.id());
            else chosen.add(unit.id());
        }
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (x < panel()) first = Math.clamp(first - (int)Math.signum(dy), 0, Math.max(0, roster.size() - rows()));
        else if (canvas(x,y)) tactical.zoom(dy);
        else return false;
        return true;
    }

    private PlayerSnapshot rowAt(double x, double y) {
        if (x >= panel() || y < ROSTER_TOP || y >= ROSTER_TOP + rows() * ROW) return null;
        int index = first + (int)(y-ROSTER_TOP)/ROW;
        return index < roster.size() ? roster.get(index) : null;
    }

    private void selectUnit(PlayerSnapshot unit, boolean add) {
        if (!add) chosen.clear();
        if (!add || !chosen.contains(unit.id())) chosen.add(unit.id());
        else chosen.remove(unit.id());
    }

    private List<PlayerSnapshot> commanded() {
        return roster.stream().filter(p -> chosen.contains(p.id()) && p.ready() && sameWorld(p))
                .limit(MAX_TARGETS).toList();
    }

    public int stagedBlueprintSize() { return blueprintJobs.size(); }
    List<SchismWorkPlans.Job> stagedBlueprint() { return blueprintJobs; }
    boolean blueprintRemoval() { return blueprintMode == BlueprintMode.REMOVE; }

    Component blueprintHint() {
        if (blueprintMode == BlueprintMode.OFF) return null;
        return Component.translatable(
                blueprintRemoval() ? "schismata.blueprint.preview_remove" : "schismata.blueprint.preview_build",
                blueprintJobs.size(),blueprintTurns * 90);
    }

    private void selectBlueprintMode(BlueprintMode mode) {
        if (mode != BlueprintMode.OFF && SchismBlueprintSelection.current() == null) {
            say("schismata.blueprint.no_file");
            return;
        }
        if (blueprintMode == mode) mode = BlueprintMode.OFF;
        clearBlueprint();
        blueprintMode = mode;
        if (mode != BlueprintMode.OFF) mine = attack = false;
    }

    public BlockPos blueprintTarget(double x, double y) {
        if (blueprintMode == BlueprintMode.OFF || !canvas(x,y)) return null;
        var hit = tactical.point(x,y,width,height,true);
        if (hit == null) return null;
        return blueprintRemoval() ? hit.getBlockPos() : hit.getBlockPos().relative(hit.getDirection());
    }

    private void stageBlueprint(BlockPos anchor) {
        clearBlueprint();
        var selected = SchismBlueprintSelection.current();
        if (selected == null) { say("schismata.blueprint.no_file"); return; }
        try {
            var layout = BlueprintBridge.plan(selected,anchor,blueprintTurns).placements();
            if (layout.isEmpty() || layout.size() > SchismWorkPlans.MAX_PLAN) {
                say("schismata.blueprint.limit",SchismWorkPlans.MAX_PLAN); return;
            }
            var draft = new ArrayList<SchismWorkPlans.Job>();
            for (var placement : layout) {
                var state = placement.state();
                if (!placement.supported() || !blueprintRemoval() && !state.equals(state.getBlock().defaultBlockState())) {
                    say("schismata.blueprint.unsupported");
                    return;
                }
                draft.add(new SchismWorkPlans.Job(placement.target(),
                        BuiltInRegistries.BLOCK.getKey(state.getBlock())));
            }
            blueprintAnchor = anchor;
            blueprintJobs = List.copyOf(draft);
        } catch (RuntimeException invalid) {
            say("schismata.blueprint.bad_plan");
        }
    }

    private void confirmBlueprint() {
        var workers = commanded().stream().map(PlayerSnapshot::id).toList();
        if (workers.isEmpty()) { say("schismata.notice.select"); return; }
        var result = SchismWorkPlans.dispatch(blueprintJobs,workers,blueprintRemoval());
        blueprintJobs = result.unassigned();
        say("schismata.blueprint.queued",result.queued(),result.alreadySatisfied(),blueprintJobs.size());
    }

    private void clearBlueprint() {
        blueprintJobs = List.of();
        blueprintAnchor = null;
    }

    private void issue(double x, double y, boolean append, boolean byType) {
        var units = commanded();
        if (units.isEmpty()) { say("schismata.notice.select"); return; }
        String dimension = world.dimension().identifier().toString();
        if (attack) {
            Mob mob = pointedAttackTarget(x, y);
            if (mob == null) { say("schismata.notice.point_attack"); return; }
            int orders = 0;
            var kind = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType());
            for (var unit : units)
                orders += byType ? SchismataOrders.attackType(unit.id(), kind, dimension, append)
                        : SchismataOrders.attack(unit.id(), mob.getUUID(), dimension, append) ? 1 : 0;
            if (orders == 0) { say(byType ? "schismata.notice.no_type" : "schismata.notice.refused"); return; }
            markAt(mob.blockPosition());
            say(byType ? "schismata.notice.attack_type" : "schismata.notice.attacking",
                    orders, mob.getName().getString());
            return;
        }
        var target = pointedBlock(x,y);
        if (target == null) { say(mine ? "schismata.notice.point_mine" : "schismata.notice.point_move"); return; }
        if (mine && byType) {
            var displayedLevel = tactical.displayLevel();
            if (displayedLevel == null) return;
            var sample = displayedLevel.getBlockState(target);
            var kind = BuiltInRegistries.BLOCK.getKey(sample.getBlock());
            int orders = 0;
            for (var unit : units) orders += SchismataOrders.mineType(unit.id(), kind, target, dimension, append);
            if (orders == 0) { say("schismata.notice.no_type"); return; }
            markAt(target);
            say("schismata.notice.mine_type", orders, sample.getBlock().getName());
            return;
        }
        int accepted = 0;
        for (int i = 0; i < units.size(); i++) {
            UUID id = units.get(i).id();
            if (mine ? tactical.displayLevel() != null && SchismataOrders.mine(id, target, BuiltInRegistries.BLOCK.getKey(tactical.displayLevel().getBlockState(target).getBlock()), dimension, append)
                    : SchismataOrders.move(id, tactical.memberTarget(target, i), dimension, append)) accepted++;
        }
        if (accepted == 0) { say("schismata.notice.refused"); return; }
        markAt(target);
        say(mine ? "schismata.notice.mining" : "schismata.notice.moving",
                accepted, target.getX(), target.getY(), target.getZ());
    }

    private void markAt(BlockPos pos) {
        mark = pos;
        markUntil = System.nanoTime() + 5_500_000_000L;
    }

    private void stop() {
        if (chosen.isEmpty()) { say("schismata.notice.select"); return; }
        for (var id : chosen) {
            SchismataOrders.stop(id);
            SchismataBuilding.clearOrders(id);
        }
        mark = null;
        say("schismata.notice.stopped", chosen.size());
    }

    private void pin() {
        var unit = roster.stream().filter(p -> chosen.contains(p.id()) && p.ready() && !p.selected()).findFirst().orElse(null);
        if (unit == null) say("schismata.notice.preview_select");
        else pin(unit);
    }

    private void pin(PlayerSnapshot unit) {
        if (!unit.ready() || unit.selected()) { say("schismata.notice.preview_select"); return; }
        if (unit.id().equals(SchismPictureInPicture.target())) {
            SchismPictureInPicture.setTarget(null);
            say("schismata.notice.preview_off");
        } else {
            SchismPictureInPicture.setTarget(unit.id());
            say("schismata.notice.preview_on", unit.name());
        }
    }

    private void say(String key, Object... args) {
        notice = Component.translatable(key, args);
        noticeUntil = System.nanoTime() + 3_800_000_000L;
    }
}
