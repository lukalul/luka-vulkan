package yt.ren.astatine.mixin.shaderpack;

import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.entity.living.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.NameTags;

/**
 * luka: with a shader pack, name tags (1.7.10's passSpecialRender) are drawn after the pack's final pass (see
 * {@link NameTags}).
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingNameTagMixin {
	@Shadow
	protected abstract void renderNameTag(LivingEntity entity, double x, double y, double z);

	@Inject(method = "renderNameTag(Lnet/minecraft/entity/living/LivingEntity;DDD)V", at = @At("HEAD"), cancellable = true)
	private void astatine$deferNameTag(LivingEntity entity, double x, double y, double z, CallbackInfo callback) {
		if (NameTags.defer(entity, () -> this.renderNameTag(entity, x, y, z))) {
			callback.cancel();
		}
	}
}
