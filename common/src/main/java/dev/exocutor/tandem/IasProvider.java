package dev.exocutor.tandem;

import dev.exocutor.tandem.api.AccountProvider;
import dev.exocutor.tandem.api.TandemApi;
import dev.exocutor.tandem.ui.PasswordScreen;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.StringUtil;

/** Optional, version-checked-at-discovery bridge for IAS 9.0.8 on Minecraft 26.3.
 * IAS owns the Microsoft browser flow, choice of encrypted storage, and token refresh.
 * This adapter never switches the Minecraft launcher's user or logs account secrets. */
public final class IasProvider implements AccountProvider {
    public enum Status { ABSENT, READY, INCOMPATIBLE, DISABLED }

    private static IasProvider installed;
    private static Status installation = Status.ABSENT;
    private final Class<?> microsoftAccount, handlerClass;
    private final Constructor<? extends Screen> microsoftScreen;
    private final Field accountEntries;
    private final Method login, name, uuid, disabled, saveStorage, storageDisclaimers;
    private final Method resultName, resultUuid, resultOnline, resultToken;

    private IasProvider(Class<?> ias) throws ReflectiveOperationException {
        var account = load("ru.vidtu.ias.account.Account");
        microsoftAccount = load("ru.vidtu.ias.account.MicrosoftAccount").asSubclass(account);
        handlerClass = load("ru.vidtu.ias.auth.handlers.LoginHandler");
        var storage = load("ru.vidtu.ias.config.IASStorage");
        var data = load("ru.vidtu.ias.auth.LoginData");
        var screen = load("ru.vidtu.ias.screen.MicrosoftCryptPopupScreen").asSubclass(Screen.class);
        microsoftScreen = screen.getDeclaredConstructor(Screen.class, Consumer.class);
        if (!microsoftScreen.trySetAccessible()) throw new IllegalAccessException("IAS add screen");
        accountEntries = storage.getField("ACCOUNTS");
        login = account.getMethod("login", handlerClass, Runnable.class);
        name = account.getMethod("name");
        uuid = account.getMethod("uuid");
        disabled = ias.getMethod("disabled");
        saveStorage = ias.getMethod("saveStorage");
        storageDisclaimers = ias.getMethod("disclaimersStorage");
        resultName = data.getMethod("name");
        resultUuid = data.getMethod("uuid");
        resultOnline = data.getMethod("online");
        resultToken = data.getMethod("token");
        handlerClass.getMethod("success", data, boolean.class);
        handlerClass.getMethod("password");
    }

    private static Class<?> load(String name) throws ClassNotFoundException {
        return Class.forName(name, false, IasProvider.class.getClassLoader());
    }

    public static void install() {
        if (installed != null) return;
        Class<?> ias;
        try {
            ias = load("ru.vidtu.ias.IAS");
        } catch (ClassNotFoundException | LinkageError ignored) {
            return;
        }
        try {
            var provider = new IasProvider(ias);
            TandemApi.register(provider);
            installed = provider;
            installation = Status.READY;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            installation = Status.INCOMPATIBLE;
            warn("bridge not compatible", ex);
        }
    }

    public static Status status() {
        var provider = installed;
        if (provider == null) return installation;
        try { return Boolean.TRUE.equals(provider.disabled.invoke(null)) ? Status.DISABLED : Status.READY; }
        catch (ReflectiveOperationException | LinkageError | RuntimeException ex) { return Status.INCOMPATIBLE; }
    }

    @Override public String id() { return "ias"; }

    @SuppressWarnings("unchecked") // The reviewed IAS API exposes List<Account>. Never serialize it ourselves.
    private List<Object> entries() throws ReflectiveOperationException {
        return (List<Object>) accountEntries.get(null);
    }

    @Override
    public List<Account> accounts() {
        requireClientThread();
        if (status() != Status.READY) return List.of();
        try {
            var rows = new ArrayList<Account>();
            for (Object entry : List.copyOf(entries())) {
                // IAS offline profiles are not Microsoft identities; use the existing offline field for those.
                if (!microsoftAccount.isInstance(entry)) continue;
                rows.add(new Account(id(), (UUID) uuid.invoke(entry), (String) name.invoke(entry), true));
            }
            return List.copyOf(rows);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            warn("could not list Microsoft profiles", ex);
            return List.of();
        }
    }

    /**
     * Opens IAS's exact native Microsoft create popup, not its global account-switch screen.
     * The callback only runs after the owner explicitly adds the account in IAS;
     * its normal encryption options, browser consent and cancel flow remain untouched.
     */
    public static boolean openMicrosoft(Screen parent, Consumer<Boolean> onAdded) {
        requireClientThread();
        var provider = installed;
        var mc = Tandem.client();
        if (provider == null || status() != Status.READY || mc.gui.screen() != parent) return false;
        try {
            final var origin = Tandem.active();
            Consumer<Object> accepted = account -> {
                // Upstream invokes this callback on the client thread, only if its popup is still open.
                requireClientThread();
                if (Tandem.active() != origin || !provider.microsoftAccount.isInstance(account)) {
                    if (Tandem.active() == origin) {
                        mc.gui.setScreen(parent);
                        onAdded.accept(false);
                    }
                    return;
                }
                boolean saved = provider.saveNewAccount(account);
                mc.gui.setScreen(parent);
                onAdded.accept(saved);
            };
            mc.gui.setScreen(provider.microsoftScreen.newInstance(parent, accepted));
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            warn("could not open Microsoft sign-in", ex);
            return false;
        }
    }

    private boolean saveNewAccount(Object account) {
        try {
            // Match the pinned IAS AccountList.add persistence path. IAS handles all protected fields.
            var accounts = entries();
            accounts.removeIf(account::equals);
            accounts.add(account);
            storageDisclaimers.invoke(null);
            saveStorage.invoke(null);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            warn("IAS could not save the new profile", ex);
            return false;
        }
    }

    @Override public CompletableFuture<User> authenticate(Account account) {
        return authenticate(account, Tandem.client().gui.screen());
    }

    /** Refresh the explicitly chosen IAS Microsoft profile, never the foreground engine user. */
    public CompletableFuture<User> authenticate(Account account, Screen owner) {
        requireClientThread();
        var mc = Tandem.client();
        var result = new CompletableFuture<User>();
        var challenge = new AtomicReference<CompletableFuture<String>>();
        result.orTimeout(125, TimeUnit.SECONDS);
        result.whenComplete((unused, error) -> {
            var prompt = challenge.getAndSet(null);
            if (prompt != null) prompt.cancel(false);
        });
        try {
            if (status() != Status.READY || owner == null || mc.gui.screen() != owner
                    || !id().equals(account.provider()) || !account.online())
                throw new IllegalStateException("IAS Microsoft profile is unavailable");
            Object entry = null;
            for (Object candidate : List.copyOf(entries())) {
                if (microsoftAccount.isInstance(candidate) && account.uuid().equals(uuid.invoke(candidate))) {
                    entry = candidate;
                    break;
                }
            }
            if (entry == null) throw new IllegalStateException("IAS profile was removed");
            Object handler = Proxy.newProxyInstance(handlerClass.getClassLoader(), new Class<?>[]{handlerClass},
                (proxy, method, args) -> switch (method.getName()) {
                    case "cancelled" -> result.isDone();
                    case "stage" -> null;  // Never retain/log arbitrary stage arguments.
                    case "password" -> {
                        var password = new CompletableFuture<String>();
                        if (!challenge.compareAndSet(null, password)) {
                            password.cancel(false);
                            yield password;
                        }
                        // IAS's local encrypted vault secret, not a Microsoft password.
                        password.whenComplete((unused, error) -> challenge.compareAndSet(password, null));
                        mc.execute(() -> {
                            if (result.isDone() || mc.gui.screen() != owner) password.cancel(false);
                            else mc.gui.setScreen(new PasswordScreen(owner, password));
                        });
                        yield password;
                    }
                    case "success" -> {
                        Object data = args[0];
                        mc.execute(() -> {
                            if (result.isDone()) return;
                            try {
                                if (mc.gui.screen() != owner)
                                    throw new IllegalStateException("IAS screen no longer active");
                                UUID authenticated = (UUID) resultUuid.invoke(data);
                                String username = (String) resultName.invoke(data);
                                if (!Boolean.TRUE.equals(resultOnline.invoke(data)) || !account.uuid().equals(authenticated)
                                        || !StringUtil.isValidPlayerName(username))
                                    throw new IllegalStateException("IAS reported a different or non-Microsoft Java profile");
                                String credential = (String) resultToken.invoke(data);
                                if (credential == null || credential.isBlank())
                                    throw new IllegalStateException("IAS did not return an authenticated Java session");
                                if (Boolean.TRUE.equals(args[1])) {
                                    try { saveStorage.invoke(null); }
                                    catch (ReflectiveOperationException ex) { warn("IAS account refresh could not be saved", ex); }
                                }
                                // Only this session's vanilla handshake and key manager consume the fresh User.
                                result.complete(new User(username, authenticated, credential, Optional.empty(), Optional.empty()));
                            } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                                warn("could not accept authenticated profile", ex);
                                result.completeExceptionally(new IllegalStateException("IAS profile verification failed"));
                            }
                        });
                        yield null;
                    }
                    case "error" -> {
                        // IAS exceptions can carry request metadata. Do not forward raw causes into Schismata UI/logs.
                        if (!result.isDone()) {
                            warn("profile refresh failed", (Throwable) args[0]);
                            result.completeExceptionally(new IllegalStateException("IAS profile refresh failed"));
                        }
                        yield null;
                    }
                    case "toString" -> "SchismataIasLogin";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
            // Match IAS LoginPopupScreen: login itself performs authentication asynchronously.
            login.invoke(entry, handler, null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            warn("launching profile refresh failed", ex);
            result.completeExceptionally(new IllegalStateException("IAS sign-in unavailable"));
        }
        return result;
    }

    private static void warn(String context, Throwable error) {
        Tandem.LOG.warn("Schismata IAS: {} ({})", context, error == null ? "unknown" : error.getClass().getSimpleName());
    }

    private static void requireClientThread() {
        if (!Tandem.client().isSameThread()) throw new IllegalStateException("IAS bridge belongs on the client thread");
    }
}
