package yt.ren.astatine.mixin.entity;

import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.render.PoseGate;

/** luka: a recording holds the body only; the name turns with the camera and is drawn every frame. */
@Mixin(EntityRenderer.class)
public abstract class PoseNameTagMixin {
	@Inject(method = "render(Lnet/minecraft/entity/Entity;DDDFF)V", at = @At("HEAD"), cancellable = true)
	private void astatine$bodyOnly(Entity entity, double x, double y, double z, float yaw, float tickDelta, CallbackInfo callback) {
		if (PoseGate.recording) callback.cancel();
	}
}
