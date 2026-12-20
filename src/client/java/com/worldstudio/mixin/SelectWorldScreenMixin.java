package com.worldstudio.mixin;

import com.worldstudio.WorldStudioClient;
import com.worldstudio.ui.GridSelectWorldScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SelectWorldScreen.class)
public abstract class SelectWorldScreenMixin extends Screen {
    @Shadow @Final protected Screen lastScreen;
    private boolean worldstudio$bypassed = false;

    protected SelectWorldScreenMixin() {
        super(null);
    }

    @Inject(method = "init", at = @At("HEAD"))
    private void worldstudio$openGridView(CallbackInfo ci) {
        if (WorldStudioClient.bypassGridOnce) {
            WorldStudioClient.bypassGridOnce = false;
            worldstudio$bypassed = true;
            return;
        }
        if (worldstudio$bypassed) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> mc.setScreenAndShow(new GridSelectWorldScreen(this.lastScreen)));
    }
}
