package dev.exocutor.tandem.ui;

import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.network.chat.Style;

/** IAS vault unlocking only; Microsoft sign-in is owned by the IAS browser flow. */
public final class PasswordScreen extends Screen {
    private final Screen parent;
    private final CompletableFuture<String> result;
    private EditBox field;
    private boolean submitted;

    public PasswordScreen(Screen parent, CompletableFuture<String> result) {
        super(Component.translatable("tandem.vault_password"));
        this.parent = parent;
        this.result = result;
    }

    @Override protected void init() {
        field = addRenderableWidget(new EditBox(font, width / 2 - 100, height / 2 - 10, 200, 20, title) {
            @Override protected MutableComponent createNarrationMessage() {
                return Component.translatable("tandem.vault_password");
            }
            @Override public boolean keyPressed(KeyEvent event) {
                return event.isCopy() || event.isCut() || super.keyPressed(event);
            }
        });
        field.setMaxLength(2048);
        field.addFormatter((text, offset) -> FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY));
        addRenderableWidget(Button.builder(Component.translatable("gui.continue"), b -> submit())
            .bounds(width / 2 - 100, height / 2 + 20, 98, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
            .bounds(width / 2 + 2, height / 2 + 20, 98, 20).build());
        setInitialFocus(field);
        result.whenComplete((ignored, error) -> {
            if (error != null) minecraft.schedule(() -> {
                if (minecraft.gui.screen() == this) minecraft.gui.setScreen(parent);
            });
        });
    }

    private void submit() {
        if (result.isDone()) return;
        String secret = field.getValue();
        field.setValue("");
        submitted = true;
        minecraft.gui.setScreen(parent); // Restore owner before IAS can complete the refresh.
        result.complete(secret);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float delta) {
        super.extractRenderState(g, x, y, delta);
        g.centeredText(font, title, width / 2, height / 2 - 35, -1);
    }

    @Override public void onClose() {
        if (field != null) field.setValue("");
        minecraft.gui.setScreen(parent);
        result.cancel(false);
    }

    @Override public void removed() {
        if (field != null) field.setValue("");
        if (!submitted) result.cancel(false);
        super.removed();
    }

    @Override public boolean isPauseScreen() { return false; }
}
