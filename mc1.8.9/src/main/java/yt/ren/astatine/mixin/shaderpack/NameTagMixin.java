package yt.ren.astatine.mixin.shaderpack;

import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.NameTags;

/**
 * luka: with a shader pack, name tags are drawn after the pack's final pass (see {@link NameTags}).
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagMixin {
	@Shadow
	protected abstract void renderNameTag(Entity entity, double x, double y, double z);

	@Inject(method = "renderNameTag(Lnet/minecraft/entity/Entity;DDD)V", at = @At("HEAD"), cancellable = true)
	private void astatine$deferNameTag(Entity entity, double x, double y, double z, CallbackInfo callback) {
		if (NameTags.defer(entity, () -> this.renderNameTag(entity, x, y, z))) {
			callback.cancel();
		}
	}
}
