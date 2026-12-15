package dev.exocutor.tandem.schismata.ui;

import dev.exocutor.tandem.SchismPictureInPicture;
import dev.exocutor.tandem.schismata.SchismataOrders;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

final class RtsOverlay {
    private static final int GOLD = 0xffe5c47c, BEIGE = 0xffeee6d1, TEAL = 0xff76d8bf, DIM = 0xff96a69f,
            EDGE = 0xff40504b, DARK = 0xec141e1b, LIGHT = 0xac32433c;
    static List<SchismPictureInPicture.Tile> previewTiles(SchismataRtsScreen s) {
        int worldWidth = s.w() - s.panel() - 12;
        int y = SchismataRtsScreen.HEADER + 5;
        return SchismPictureInPicture.tiles(true, s.w() - 6, y,
                Math.min(worldWidth, Math.max(116, worldWidth * 3 / 5)),
                s.h() - SchismataRtsScreen.FOOTER - y - 4);
    }

    static boolean overInset(SchismataRtsScreen s, double x, double y) {
        for (var tile : previewTiles(s))
            if (tile.contains(x, y)) return true;
        return false;
    }

    static UUID takeControlAt(SchismataRtsScreen s, double x, double y) {
        for (var tile : previewTiles(s))
            if (takeButton(tile).contains(x, y)) return tile.preview().id();
        return null;
    }

    private static Button takeButton(SchismPictureInPicture.Tile tile) {
        int pad = tile.width() >= 8 && tile.height() >= 8 ? 2 : 0;
        int inner = tile.width() - pad * 2;
        int w = Math.min(68, inner >= 28 ? inner * 3 / 4 : inner);
        int h = Math.max(1, Math.min(13, tile.height() - tile.labelHeight() - pad));
        return new Button(tile.x() + tile.width() - w - pad, tile.y() + tile.height() - h - pad, w, h);
    }

    private static void drawTakeButton(GuiGraphicsExtractor g, Font f, Button button, int mouseX, int mouseY) {
        boolean hover = button.contains(mouseX, mouseY);
        g.fill(button.x, button.y, button.x + button.w, button.y + button.h, hover ? 0xFF406C59 : 0xEC243D32);
        g.outline(button.x, button.y, button.w, button.h, hover ? GOLD : TEAL);
        Component label = Component.translatable("schismata.preview.take_control");
        String name = label.getString();
        float scale = Math.min(1f, Math.min((button.w - 4) / (float) Math.max(1, f.width(name)),
                (button.h - 1) / (float) f.lineHeight));
        if (button.h >= 6 && button.w >= 8) {
            if (scale < 0.5f) {
                name = ">";
                scale = Math.min(1f, (button.h - 1) / (float) f.lineHeight);
            }
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(button.x + button.w / 2f, button.y + (button.h - f.lineHeight * scale) / 2);
                pose.scale(scale, scale);
                g.centeredText(f, name, 0, 0, BEIGE);
            } finally {
                pose.popMatrix();
            }
        }
        if (hover && (scale < 0.7f || !name.equals(label.getString())))
            g.setTooltipForNextFrame(f, label, mouseX, mouseY);
    }

    private record Button(int x, int y, int w, int h) {
        boolean contains(double px, double py) { return px >= x && px < x + w && py >= y && py < y + h; }
    }
    static void draw(SchismataRtsScreen s, GuiGraphicsExtractor g, Font f, int mouseX, int mouseY) {
        int w = s.w(), h = s.h(), panel = s.panel();
        g.enableScissor(panel+1, SchismataRtsScreen.HEADER, w, h-SchismataRtsScreen.FOOTER);
        for (var u : s.roster()) {
            var pt = s.projectUnit(u.id());
            if (pt == null || !s.canvas(pt.x,pt.y)) continue;
            int x=(int)pt.x, y=(int)pt.y, color = u.selected() ? GOLD : s.chosen(u.id()) ? TEAL : BEIGE;
            g.fill(x-5,y-5,x+6,y+6,DARK);
            g.outline(x-6,y-6,13,13,color);
            g.fill(x-1,y-1,x+2,y+2,color);
            String label = f.plainSubstrByWidth(u.name(), 90);
            g.fill(x-f.width(label)/2-3,y-19,x+(f.width(label)+1)/2+3,y-8,DARK);
            g.centeredText(f,label,x,y-18,color);
        }
        for (var job : s.stagedBlueprint()) {
            var point = s.project(Vec3.atCenterOf(job.pos()));
            if (point == null || !s.canvas(point.x,point.y)) continue;
            int x=(int)point.x, y=(int)point.y;
            int ink = s.blueprintRemoval() ? 0xFFFF947B : TEAL;
            g.fill(x-5,y-5,x+6,y+6,s.blueprintRemoval() ? 0x66FF6040 : 0x6666E0C3);
            g.outline(x-6,y-6,13,13,ink);
            if (s.blueprintRemoval()) g.fill(x-4,y,x+5,y+1,ink);
            else {
                g.fill(x-4,y,x+5,y+1,ink);
                g.fill(x,y-4,x+1,y+5,ink);
            }
        }
        if (s.markedBlock() != null) {
            var world = Vec3.atCenterOf(s.markedBlock()).add(0,.45,0);
            var pt = s.project(world);
            if (pt != null && s.canvas(pt.x,pt.y)) {
                int x=(int)pt.x,y=(int)pt.y;
                g.fill(x-10,y-10,x+11,y+11,0x363fdac5);
                g.outline(x-10,y-10,21,21,GOLD);
                g.fill(x-6,y,x+7,y+1,GOLD);
                g.fill(x,y-6,x+1,y+7,GOLD);
            }
        }
        if (s.marquee()) {
            int l=(int)Math.min(s.sx(),s.ex()),r=(int)Math.max(s.sx(),s.ex());
            int t=(int)Math.min(s.sy(),s.ey()),b=(int)Math.max(s.sy(),s.ey());
            g.fill(l,t,r,b,0x3566e0c3);
            g.outline(l,t,Math.max(1,r-l),Math.max(1,b-t),TEAL);
        }
        g.disableScissor();

        g.fill(0,0,w,SchismataRtsScreen.HEADER,DARK);
        g.fill(0,SchismataRtsScreen.HEADER-1,w,SchismataRtsScreen.HEADER,EDGE);
        g.fill(0,SchismataRtsScreen.HEADER,panel,h-SchismataRtsScreen.FOOTER,DARK);
        g.fill(panel-1,SchismataRtsScreen.HEADER,panel,h-SchismataRtsScreen.FOOTER,EDGE);
        g.text(f,Component.translatable("schismata.title"),7,6,GOLD);
        g.text(f,Component.translatable("schismata.header",s.selectedCount(),s.runnableCount()),7,16,DIM);
        g.fill(w-26,6,w-5,22,LIGHT);
        g.centeredText(f,"×",w-16,9,BEIGE);

        if (SchismataRts.supportsNativeCutaway()) {
            drawLayerButton(g, f, w-74, "-", "schismata.cutaway.lower", mouseX, mouseY);
            drawLayerButton(g, f, w-52, "+", "schismata.cutaway.raise", mouseX, mouseY);
        }

        final int part = panel / 4;
        chip(g, f, 3, part - 1, "schismata.move", !s.mineMode() && !s.attackMode());
        chip(g, f, part + 1, 2 * part - 1, "schismata.mine", s.mineMode());
        chip(g, f, 2 * part + 1, 3 * part - 1, "schismata.attack", s.attackMode());
        chip(g, f, 3 * part + 1, panel - 3, "schismata.stop", false);
        int first = s.firstRow();
        for (int index=first; index<Math.min(first+s.rows(),s.roster().size()); index++) {
            var u = s.roster().get(index);
            int y = SchismataRtsScreen.ROSTER_TOP+(index-first)*SchismataRtsScreen.ROW;
            boolean active=u.selected(), chosen=s.chosen(u.id()), inWorld=SchismataRtsScreen.sameWorld(u);
            int color = active ? GOLD : u.ready() && inWorld ? TEAL : DIM;
            g.fill(3,y,panel-3,y+20,chosen ? 0xdf304e42 : 0x87313c37);
            if (chosen) g.fill(3,y,5,y+20,color);
            boolean pinned=u.id().equals(SchismPictureInPicture.target());
            String name=f.plainSubstrByWidth(u.name(),panel-39-(pinned?8:0));
            g.text(f,name,8,y+2,BEIGE);
            if (pinned) g.text(f,"◆",panel-34,y+2,GOLD);
            String state = !u.ready() ? Component.translatable("schismata.unit.offline").getString()
                    : !inWorld ? Component.translatable("schismata.unit.other_world").getString()
                    : dev.exocutor.tandem.schismata.SchismataBuilding.hasOrders(u.id())
                    ? dev.exocutor.tandem.schismata.SchismataBuilding.status(u.id()) : SchismataOrders.status(u.id());
            if (state == null || state.isBlank()) state=Component.translatable(active ? "schismata.unit.current" : "schismata.unit.idle").getString();
            g.text(f,f.plainSubstrByWidth(state,panel-34),8,y+12,color);
            if (u.ready() && inWorld) {
                boolean hover = s.locateColumn(mouseX) && mouseY >= y && mouseY < y + SchismataRtsScreen.ROW;
                int cx = panel - 14, cy = y + 10;
                g.fill(panel-24,y+1,panel-4,y+19,hover ? LIGHT : DARK);
                g.outline(cx-4,cy-4,9,9,hover ? GOLD : TEAL);
                g.fill(cx-1,cy-1,cx+2,cy+2,hover ? GOLD : TEAL);
                if (hover) g.setTooltipForNextFrame(f, Component.translatable("schismata.roster.locate"), mouseX, mouseY);
            }
        }

        for (var tile : previewTiles(s)) {
            SchismPictureInPicture.drawTile(g, f, tile, true);
            SchismPictureInPicture.drawTaskList(g, f, tile, mouseX, mouseY);
            drawTakeButton(g, f, takeButton(tile), mouseX, mouseY);
        }
        g.fill(0,h-SchismataRtsScreen.FOOTER,w,h,DARK);
        g.fill(0,h-SchismataRtsScreen.FOOTER,w,h-SchismataRtsScreen.FOOTER+1,EDGE);
        Component notice = s.notice();
        if (notice == null) notice = s.blueprintHint();
        if (notice == null) {
            var hit = !s.attackMode() && !s.marquee() && s.canvas(mouseX,mouseY) ? s.pointedBlock(mouseX,mouseY) : null;
            Component hint = s.terrainHint();
            notice = hit == null ? (hint == null ? Component.translatable("schismata.notice.ready") : hint)
                    : Component.translatable(s.mineMode() ? "schismata.target.mine" : "schismata.target.move",
                        hit.getX(),hit.getY(),hit.getZ());
        }
        line(g,f,notice,7,h-28,w-14,GOLD);
        line(g,f,Component.translatable("schismata.hint.select"),7,h-18,w-14,BEIGE);
        line(g,f,Component.translatable("schismata.hint.camera"),7,h-8,w-14,DIM);
    }

    private static void drawLayerButton(GuiGraphicsExtractor g, Font f, int x, String icon,
            String hint, int mouseX, int mouseY) {
        boolean hover = mouseX >= x && mouseX < x + 20 && mouseY >= 6 && mouseY < 22;
        g.fill(x,6,x+20,22,hover ? LIGHT : DARK);
        g.outline(x,6,20,16,hover ? GOLD : TEAL);
        g.centeredText(f,icon,x+10,9,hover ? GOLD : BEIGE);
        if (hover) g.setTooltipForNextFrame(f,Component.translatable(hint),mouseX,mouseY);
    }

    private static void chip(GuiGraphicsExtractor g, Font f, int x, int right, String key, boolean active) {
        g.fill(x, 31, right, 47, active ? 0xec3f6658 : LIGHT);
        String label = Component.translatable(key).getString();
        float scale = Math.min(1f, (right - x - 4) / (float) Math.max(1, f.width(label)));
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate((x + right) / 2f, 39 - f.lineHeight * scale / 2);
            pose.scale(scale, scale);
            g.centeredText(f, label, 0, 0, active ? TEAL : BEIGE);
        } finally {
            pose.popMatrix();
        }
    }
    private static void line(GuiGraphicsExtractor g,Font f,Component text,int x,int y,int max,int color) {
        g.text(f,f.plainSubstrByWidth(text.getString(),max),x,y,color);
    }
}
