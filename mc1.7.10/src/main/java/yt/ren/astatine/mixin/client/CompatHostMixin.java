package yt.ren.astatine.mixin.client;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Compat host hooks: the game thread's class loader and the LWJGL2-style Display fields overlay code reads. */
@Mixin(Minecraft.class)
public abstract class CompatHostMixin {
	@Inject(method = "init", at = @At("HEAD"))
	private void astatine$wrapGameThread(CallbackInfo callback) {
		if (yt.ren.astatine.compat.host.CompatHost.isInstalled()) {
			yt.ren.astatine.compat.host.CompatHost.wrapGameThread();
		}
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void astatine$legacyDisplayTick(CallbackInfo callback) {
		if (yt.ren.astatine.compat.host.CompatHost.isInstalled()) {
			yt.ren.astatine.compat.host.LegacyDisplay.tickSync();
		}
	}
}
