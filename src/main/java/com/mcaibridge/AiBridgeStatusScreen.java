package com.mcaibridge;

import com.cnhub.api.CnHubApi;
import net.minecraft.class_2561;
import net.minecraft.class_332;
import net.minecraft.class_4185;
import net.minecraft.class_437;

public class AiBridgeStatusScreen extends class_437 {
    private final class_437 parent;

    public AiBridgeStatusScreen(class_437 parent) {
        super(class_2561.method_43470("MC AI 世界桥接器 · 状态面板"));
        this.parent = parent;
    }

    @Override
    protected void method_25426() {
        super.method_25426();
        int cx = this.field_22789 / 2;
        int cy = this.field_22790 / 2;
        boolean on = CnHubApi.isEnabled("mcaibridge");

        this.method_37063(class_4185.method_46430(
                class_2561.method_43470(on ? "当前状态：已开启（点击暂停桥接）" : "当前状态：已暂停（点击重新启动）"),
                btn -> {
                    CnHubApi.setEnabled("mcaibridge", !on,
                            this.field_22787 != null ? this.field_22787.method_1576() : null, true);
                    this.method_37067();
                    this.method_25426();
                }).method_46434(cx - 105, cy - 8, 210, 22).method_46431());

        this.method_37063(class_4185.method_46430(
                class_2561.method_43470("返回"),
                btn -> this.method_25419()).method_46434(cx - 60, cy + 24, 120, 20).method_46431());
    }

    @Override
    public void method_25419() {
        if (this.field_22787 != null) {
            this.field_22787.method_1507(parent);
        }
    }

    @Override
    public void method_25394(class_332 ctx, int mouseX, int mouseY, float delta) {
        this.method_25420(ctx, mouseX, mouseY, delta);
        int cx = this.field_22789 / 2;
        int cy = this.field_22790 / 2;
        ctx.method_25294(cx - 140, cy - 58, cx + 140, cy + 54, 0xCC121822);
        ctx.method_49601(cx - 140, cy - 58, 280, 112, 0xFF3CC2BC);
        ctx.method_25300(this.field_22793, "§bMC AI 世界桥接器 (底层工具)", cx, cy - 46, 0xFFFFFFFF);
        boolean active = McAiBridgeServer.isRunning();
        ctx.method_25300(this.field_22793,
                "HTTP 服务: 127.0.0.1:" + McAiBridgeServer.HTTP_PORT + "  " + (active ? "§a[监听中]" : "§c[已停止]"),
                cx, cy - 28, 0xFFD0E4F0);
        super.method_25394(ctx, mouseX, mouseY, delta);
    }
}
