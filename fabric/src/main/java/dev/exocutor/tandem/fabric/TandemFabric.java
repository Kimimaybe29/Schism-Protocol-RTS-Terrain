package dev.exocutor.tandem.fabric;

import dev.exocutor.tandem.Tandem;
import dev.exocutor.tandem.api.SchismRuntime;
import dev.exocutor.tandem.schismata.SchismataOrders;
import dev.exocutor.tandem.schismata.nav.SchismNavigation;
import dev.exocutor.tandem.schismata.ui.SchismataRts;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

public final class TandemFabric implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        Tandem.init();
        net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
                dispatcher.register(net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal("schismblueprint")
                    .then(net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument("file",
                            com.mojang.brigadier.arguments.StringArgumentType.string())
                        .executes(ctx -> {
                            try {
                                String name = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "file");
                                dev.exocutor.tandem.schismata.blueprint.SchismBlueprintSelection.load(ctx.getSource().getClient(), name);
                                ctx.getSource().sendFeedback(net.minecraft.network.chat.Component.translatable("schismata.blueprint.loaded", name));
                                return 1;
                            } catch (Exception e) {
                                ctx.getSource().sendError(net.minecraft.network.chat.Component.translatable("schismata.blueprint.read_failed"));
                                return 0;
                            }
                        }))));
        var mods = net.fabricmc.loader.api.FabricLoader.getInstance();
        dev.exocutor.tandem.schismata.ui.SchismataRts.setOptionalLodAvailable(
                mods.isModLoaded("voxy") || mods.isModLoaded("distanthorizons"));
        dev.exocutor.tandem.schismata.ui.SchismataRts.setNativeCutawaySupported(
                !(mods.isModLoaded("sodium") || mods.isModLoaded("voxy")
                    || mods.isModLoaded("distanthorizons") || mods.isModLoaded("selective_rendering")));
        KeyMappingHelper.registerKeyMapping(Tandem.SWITCH_KEY);
        KeyMappingHelper.registerKeyMapping(Tandem.CYCLE_KEY);
        KeyMappingHelper.registerKeyMapping(SchismataRts.TOGGLE_KEY);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> SchismNavigation.shutdown());
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            if (SchismNavigation.install()) {
                SchismataOrders.installNavigation(new SchismataOrders.Navigation() {
                    public boolean move(UUID id, BlockPos feet) { return SchismNavigation.move(id, feet); }
                    public void stop(UUID id) { SchismNavigation.stop(id); }
                    public boolean active(UUID id) { return SchismNavigation.active(id); }
                });
            }
        });
        SchismataOrders.installMining(new SchismataOrders.Mining() {
            public SchismataOrders.MineStep step(UUID id, BlockPos target) {
                return SchismataOrders.MineStep.valueOf(SchismRuntime.mine(id, target).name());
            }
            public void cancel(UUID id) { SchismRuntime.cancelMine(id); }
        });
    }
}
