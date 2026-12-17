package com.mcaibridge;

import com.cnhub.api.CnHubApi;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.minecraft.class_310;

public class McAiBridgeMod implements ModInitializer, ClientModInitializer {
    @Override
    public void onInitialize() {
        CnHubApi.registerMod(new CnHubApi.ModDescriptor(
                "mcaibridge",
                "AI 世界桥接器",
                "本地 HTTP(18080) 与世界建筑检测接口",
                CnHubApi.ModCategory.UTILITY,
                80,
                true,
                (enabled, server) -> {
                    if (enabled) {
                        McAiBridgeServer.ensureStarted("cnhub-enable");
                    } else {
                        McAiBridgeServer.shutdown();
                    }
                }
        ));
        if (CnHubApi.isEnabled("mcaibridge")) {
            McAiBridgeServer.ensureStarted("fabric-main-init");
        }
        BridgeNetworking.registerServer();
    }

    @Override
    public void onInitializeClient() {
        CnHubApi.setClientMenuOpener("mcaibridge", () -> {
            class_310 mc = class_310.method_1551();
            if (mc != null) {
                mc.method_1507(new AiBridgeStatusScreen(mc.field_1755));
            }
        });
        if (CnHubApi.isEnabled("mcaibridge")) {
            McAiBridgeServer.ensureStarted("fabric-client-init");
        }
        BridgeClientNetworking.registerClient();
    }
}
