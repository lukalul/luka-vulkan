package yt.ren.astatine.mixin.client;

import net.minecraft.client.ParticleManager;
import net.minecraft.client.entity.particle.Particle;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.compat.ParticleCull;

/** luka: particles in sections the terrain culling hid are not drawn (see {@link ParticleCull}). Layers 0-2 only. */
@Mixin(ParticleManager.class)
public abstract class ParticleCullMixin {
	@Inject(method = "render(Lnet/minecraft/entity/Entity;F)V", at = @At("HEAD"), require = 0)
	private void astatine$particleCullBegin(Entity camera, float tickDelta, CallbackInfo callback) {
		ParticleCull.begin();
	}

	@Inject(method = "render(Lnet/minecraft/entity/Entity;F)V", at = @At("RETURN"), require = 0)
	private void astatine$particleCullEnd(Entity camera, float tickDelta, CallbackInfo callback) {
		ParticleCull.end();
	}

	@Redirect(method = "render(Lnet/minecraft/entity/Entity;F)V", require = 0, at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/entity/particle/Particle;render(Lnet/minecraft/client/render/vertex/BufferBuilder;Lnet/minecraft/entity/Entity;FFFFFF)V"))
	private void astatine$particleCull(Particle particle, BufferBuilder buffer, Entity camera, float tickDelta, float a, float b, float c, float d, float e) {
		if (ParticleCull.visible(particle.x, particle.y, particle.z)) particle.render(buffer, camera, tickDelta, a, b, c, d, e);
	}
}
