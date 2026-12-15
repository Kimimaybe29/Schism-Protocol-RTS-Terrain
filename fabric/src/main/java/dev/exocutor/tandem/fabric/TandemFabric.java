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
