package yt.ren.astatine.mixin.shaderpack;

import net.minecraft.client.options.GameOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * The pack's cloud setting. 1.7.10 has no cloud mode option: renderClouds() says whether clouds draw at all, and the
 * fancy / fast choice follows the graphics setting (WorldRendererPhasesMixin handles that half).
 */
@Mixin(GameOptions.class)
public abstract class GameOptionsMixin {
	@Inject(method = "renderClouds()Z", at = @At("RETURN"), cancellable = true)
	private void astatine$cloudRenderMode(CallbackInfoReturnable<Boolean> callback) {
		if (callback.getReturnValueZ() && Shaderpacks.isActive() && Shaderpacks.cloudRenderMode(-1) == 0) {
			callback.setReturnValue(false);
		}
	}
}
