package yt.ren.astatine.mixin.client;

import net.minecraft.client.ParticleManager;
import net.minecraft.client.entity.particle.Particle;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.compat.ParticleCull;

/**
 * luka: particles in sections the terrain culling hid are not drawn (see {@link ParticleCull}). Layers 0-2 only. The
 * light lookup in front of each draw is skipped for them too.
 * Priority above hcfopt's EffectRendererMixin (1000): both redirect the same two calls, and before 2026-12-04 hcfopt's won,
 * so with this renderer installed no particle was culled at all (hcfopt leaves culling to the renderer when it is there).
 */
@Mixin(value = ParticleManager.class, priority = 1100)
public abstract class ParticleCullMixin {
	@Unique private static boolean astatine$show = true;

	@Inject(method = "render(Lnet/minecraft/entity/Entity;F)V", at = @At("HEAD"), require = 0)
	private void astatine$particleCullBegin(Entity camera, float tickDelta, CallbackInfo callback) {
		ParticleCull.begin();
	}

	@Inject(method = "render(Lnet/minecraft/entity/Entity;F)V", at = @At("RETURN"), require = 0)
	private void astatine$particleCullEnd(Entity camera, float tickDelta, CallbackInfo callback) {
		ParticleCull.end();
	}

	@Redirect(method = "render(Lnet/minecraft/entity/Entity;F)V", require = 0, at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/entity/particle/Particle;getLightLevel(F)I"))
	private int astatine$particleCullLight(Particle particle, float tickDelta) {
		astatine$show = ParticleCull.visible(particle.x, particle.y, particle.z);
		return astatine$show ? particle.getLightLevel(tickDelta) : 0;
	}

	@Redirect(method = "render(Lnet/minecraft/entity/Entity;F)V", require = 0, at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/entity/particle/Particle;render(Lnet/minecraft/client/render/vertex/Tesselator;FFFFFF)V"))
	private void astatine$particleCull(Particle particle, Tesselator tesselator, float tickDelta, float a, float b, float c, float d, float e) {
		if (astatine$show) particle.render(tesselator, tickDelta, a, b, c, d, e);
	}
}
