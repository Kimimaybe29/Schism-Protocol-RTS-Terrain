package dev.exocutor.tandem.ui;

import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import dev.exocutor.tandem.*;
import dev.exocutor.tandem.api.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

import net.minecraft.client.User;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

public final class AccountScreen extends Screen {
    private final Screen parent;
    private EditBox address, name;
    private String serverText = "", nameText = "";
    private Component status = Tandem.takeStatus();
    private int page;
    private boolean busy;
    private boolean cancelled;
    private CompletableFuture<?> pending;

    public AccountScreen(Screen parent) {
        super(Component.literal("Tandem"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        Tandem.trackCurrent();
        int w = Math.min(310, width - 20), left = (width - w) / 2;
        if (serverText.isBlank() && Tandem.active() != null && Tandem.active().server != null)
            serverText = Tandem.active().server.ip;
        address = addRenderableWidget(new EditBox(font, left, 36, w, 20, Component.translatable("tandem.server")));
        address.setHint(Component.translatable("tandem.server"));
        address.setMaxLength(255);
        address.setValue(serverText);
        address.setResponder(t -> serverText = t);
        address.setEditable(!busy);
        name = addRenderableWidget(new EditBox(font, left, 64, w - 84, 20, Component.translatable("tandem.nickname")));
        name.setHint(Component.translatable("tandem.nickname"));
        name.setMaxLength(16);
        name.setValue(nameText);
        name.setResponder(t -> nameText = t);
        name.setEditable(!busy);
        if (IasProvider.status() != IasProvider.Status.READY)
            name.setTooltip(Tooltip.create(Component.translatable("tandem.ias_hint")));
        Button join = addRenderableWidget(Button.builder(Component.translatable("tandem.join"), b -> {
            try {
                User user = Tandem.offline(name.getValue());
                if (!Config.offlineNames.contains(user.getName())) {
                    Config.offlineNames.add(user.getName());
                    Config.save();
                }
                connect(user, ProfileKeyPairManager.EMPTY_KEY_MANAGER);
            } catch (RuntimeException ex) {
                status = Component.translatable(ex.getMessage());
            }
        }).bounds(left + w - 80, 64, 80, 20).build());
        join.active = !busy;
        List<RunnableRow> rows = new ArrayList<>();
        for (Session session : Tandem.sessions()) {
            rows.add(new RunnableRow(session.user.getName()
                    + (session.server == null ? "" : " — " + session.server.ip)
                    + (session == Tandem.active() ? " (" + Component.translatable("tandem.active").getString() + ")" : ""), () -> {
                Tandem.select(session);
                minecraft.gui.setScreen(null);
            }, () -> {
                Tandem.disconnect(session);
                rebuildWidgets();
            }));
        }
        User current = minecraft.getUser();
        var currentKeys = minecraft.getProfileKeyPairManager();
        rows.add(new RunnableRow(Component.translatable("tandem.connect_as", current.getName()).getString(),
                () -> connect(current, currentKeys), null));
        for (AccountProvider provider : TandemApi.PROVIDERS)
            for (AccountProvider.Account account : provider.accounts()) {
                String label = provider instanceof IasProvider
                    ? Component.translatable("tandem.ias_entry", account.name()).getString()
                    : account.name() + "  [" + provider.id() + "]";
                rows.add(new RunnableRow(label, () -> authenticate(provider, account), null));
            }
        for (String offline : Config.offlineNames) {
            rows.add(new RunnableRow(offline, () -> connect(Tandem.offline(offline), ProfileKeyPairManager.EMPTY_KEY_MANAGER), () -> {
                Config.offlineNames.remove(offline);
                Config.save();
                rebuildWidgets();
            }));
        }
        int perPage = Math.max(1, (height - 194) / 24), pages = Math.max(1, (rows.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        for (int i = 0; i < perPage && page * perPage + i < rows.size(); i++) {
            RunnableRow row = rows.get(page * perPage + i);
            int y = 96 + i * 24;
            Button button = addRenderableWidget(Button.builder(Component.literal(row.name), b -> row.action.run()).bounds(left, y, w - (row.remove == null ? 0 : 25), 20).build());
            button.active = !busy;
            if (row.remove != null) {
                var remove = addRenderableWidget(Button.builder(Component.literal("×"), b -> row.remove.run())
                    .bounds(left + w - 21, y, 21, 20).build());
                remove.active = !busy;
            }
        }
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), b -> {
                page = Math.floorMod(page - 1, pages);
                rebuildWidgets();
            }).bounds(left, height - 72, 25, 20).build());
            addRenderableWidget(Button.builder(Component.literal(">"), b -> {
                page = (page + 1) % pages;
                rebuildWidgets();
            }).bounds(left + w - 25, height - 72, 25, 20).build());
        }
        var iasStatus = IasProvider.status();
        var microsoft = addRenderableWidget(Button.builder(Component.translatable(
                iasStatus == IasProvider.Status.ABSENT ? "tandem.ias_install" : "tandem.ias_add_microsoft"),
            b -> {
                if (iasStatus == IasProvider.Status.ABSENT) {
                    ConfirmLinkScreen.confirmLink(this, java.net.URI.create("https://modrinth.com/version/oS3Q4s88")).onPress(b);
                } else if (!IasProvider.openMicrosoft(this, added -> {
                    status = Component.translatable(added ? "tandem.ias_added" : "tandem.ias_add_failed");
                    page = 0;
                    rebuildWidgets();
                })) {
                    status = iasHint();
                    rebuildWidgets();
                }
            }).bounds(left + 29, height - 72, w - 58, 20).build());
        microsoft.active = !busy && (iasStatus == IasProvider.Status.READY || iasStatus == IasProvider.Status.ABSENT);
        microsoft.setTooltip(Tooltip.create(iasHint()));
        addRenderableWidget(Button.builder(Component.translatable("tandem.animations", Component.translatable(Config.animations ? "options.on" : "options.off")), b -> {
            Config.animations = !Config.animations;
            Config.save();
            rebuildWidgets();
        }).bounds(left, height - 48, w / 2 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(left + w / 2 + 2, height - 48, w / 2 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("tandem.sponsor"),
                ConfirmLinkScreen.confirmLink(this, java.net.URI.create("https://launcher.ctf.mom")))
                .bounds(left, height - 24, w, 20).build());
    }

    private Component iasHint() {
        return Component.translatable(switch (IasProvider.status()) {
            case ABSENT -> "tandem.ias_missing";
            case DISABLED -> "tandem.ias_disabled";
            case INCOMPATIBLE -> "tandem.ias_incompatible";
            case READY -> "tandem.ias_hint";
        });
    }

    private void authenticate(AccountProvider provider, AccountProvider.Account account) {
        if (busy) return;
        final String destination = serverText.trim();
        if (!validServer(destination)) return;
        final var origin = Tandem.active();
        busy = true;
        status = Component.translatable("tandem.authenticating");
        rebuildWidgets();
        final CompletableFuture<User> authentication;
        try {
            authentication = provider instanceof IasProvider ias
                ? ias.authenticate(account, this)
                : provider.authenticate(account);
        } catch (RuntimeException | LinkageError ex) {
            busy = false;
            status = Component.translatable("tandem.auth_failed");
            rebuildWidgets();
            return;
        }
        pending = authentication;
        final var proxy = minecraft.getProxy();
        final var profileDirectory = minecraft.gameDirectory.toPath();
        authentication.thenApplyAsync(user -> {
            // Only the chosen, freshly authenticated session owns this profile key manager.
            ProfileKeyPairManager keys = account.online()
                ? ProfileKeyPairManager.create(MinecraftServicesDiscoveryService.create(proxy)
                    .createUserApiService(user.getAccessToken()), user, profileDirectory)
                : ProfileKeyPairManager.EMPTY_KEY_MANAGER;
            return new AbstractMap.SimpleImmutableEntry<>(user, keys);
        }, Util.ioPool()).whenComplete((pair, error) -> minecraft.execute(() -> {
            if (pending != authentication) return;
            pending = null;
            busy = false;
            if (cancelled || minecraft.gui.screen() != this || Tandem.active() != origin) return;
            if (error != null) {
                var reason = error instanceof CompletionException ? error.getCause() : error;
                status = Component.translatable(reason instanceof TimeoutException
                    ? "tandem.ias_timed_out" : "tandem.auth_failed");
                rebuildWidgets();
            } else if (!connect(pair.getKey(), pair.getValue(), destination)) rebuildWidgets();
        }));
    }

    private boolean validServer(String destination) {
        if (destination.isEmpty()) {
            status = Component.translatable("tandem.enter_server");
            return false;
        }
        if (!ServerAddress.isValidAddress(destination)) {
            status = Component.translatable("tandem.bad_server");
            return false;
        }
        return true;
    }

    private void connect(User user, ProfileKeyPairManager keys) { connect(user, keys, serverText.trim()); }

    private boolean connect(User user, ProfileKeyPairManager keys, String destination) {
        if (!validServer(destination)) return false;
        try {
            Tandem.connect(user, keys, new ServerData("Schismata", destination, ServerData.Type.OTHER));
            return true;
        } catch (RuntimeException ex) {
            String reason = ex.getMessage();
            status = Component.translatable(reason != null && reason.matches("tandem\\.[a-z_]+")
                ? reason : "tandem.connect_failed");
            return false;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float delta) {
        super.extractRenderState(g, x, y, delta);
        g.centeredText(font, title, width / 2, 16, -1);
        int contentWidth = Math.min(310, width - 20);
        g.textWithWordWrap(font, status, (width - contentWidth) / 2, height - 96, contentWidth, 0xffffaaaa);
    }

    @Override
    public void onClose() {
        cancelled = true;
        if (pending != null && !pending.isDone()) pending.cancel(false);
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private record RunnableRow(String name, Runnable action, Runnable remove) {
    }
}
