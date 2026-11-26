package yt.ren.astatine.mixin.client;

import org.lwjgl.opengl.DisplayMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pl.tomgirl.pylon.window.DisplaySdl;
import yt.ren.astatine.window.Headless;

/**
 * luka: a headless game (-Dluka.headless=true) stays a window of the size it was started with. SDL's offscreen
 * driver has a pretend 1024x768 screen, and fullscreen (the game's own, or luka's borderless) would take that size,
 * which changes the HUD scale of the render. The launcher picks the size instead. The "desktop" is the window's own
 * size too: the game and luka's borderless take the desktop size when they go fullscreen (the game's size, not SDL's).
 */
@Mixin(value = DisplaySdl.class, remap = false)
public abstract class HeadlessDisplayMixin {
    @Shadow(remap = false)
    public abstract int getWidth();

    @Shadow(remap = false)
    public abstract int getHeight();

    @Inject(method = "setFullscreen", at = @At("HEAD"), cancellable = true, remap = false)
    private void astatine$stayWindowed(boolean fullscreen, CallbackInfo ci) {
        if (fullscreen && Headless.enabled) ci.cancel();
    }

    @Inject(method = "getDesktopDisplayMode", at = @At("HEAD"), cancellable = true, remap = false)
    private void astatine$desktopIsWindow(CallbackInfoReturnable<DisplayMode> cir) {
        if (Headless.enabled && getWidth() > 0 && getHeight() > 0) cir.setReturnValue(new DisplayMode(getWidth(), getHeight()));
    }
}
