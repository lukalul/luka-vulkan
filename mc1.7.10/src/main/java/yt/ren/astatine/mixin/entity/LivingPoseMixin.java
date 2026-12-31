package yt.ren.astatine.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.entity.living.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;
import yt.ren.astatine.render.GL;
import yt.ren.astatine.render.PoseGate;
import yt.ren.astatine.render.geometry.Poses;

/** luka: shows an entity from its recording (see {@link Poses}). After other mods' own first steps, which may leave it out. */
@Mixin(value = LivingEntityRenderer.class, priority = 1500)
public abstract class LivingPoseMixin implements Poses.Drawing {
	@Shadow
	public abstract void render(LivingEntity entity, double x, double y, double z, float yaw, float tickDelta);

	@Shadow
	protected abstract void renderNameTag(LivingEntity entity, double x, double y, double z);

	@Inject(method = "render(Lnet/minecraft/entity/living/LivingEntity;DDDFF)V", at = @At("HEAD"), cancellable = true, require = 0)
	private void astatine$fromRecording(LivingEntity entity, double x, double y, double z, float yaw, float tickDelta, CallbackInfo callback) {
		if (PoseGate.recording) {
			// a renderer moves some entities before it draws them (sneaking players): that is in the place given every frame
			if (x != 0.0 || y != 0.0 || z != 0.0) GL.translate((float) -x, (float) -y, (float) -z);
			return;
		}
		if (!Poses.open) return;
		Poses.Body body = Poses.of(entity);
		if (body == null) return;
		if (!Poses.refresh(body, entity, Poses.look(entity), yaw, this)) return;
		Poses.shown++;
		Native.poseShow(Poses.id(body), (float) x, (float) y, (float) z, tickDelta);
		this.renderNameTag(entity, x, y, z);
		callback.cancel();
	}

	/** A recording holds the body only; the name turns with the camera and is drawn every frame. */
	@WrapOperation(method = "render(Lnet/minecraft/entity/living/LivingEntity;DDDFF)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/render/entity/LivingEntityRenderer;renderNameTag(Lnet/minecraft/entity/living/LivingEntity;DDD)V"), require = 0)
	private void astatine$bodyOnly(LivingEntityRenderer self, LivingEntity entity, double x, double y, double z, Operation<Void> name) {
		if (!PoseGate.recording) name.call(self, entity, x, y, z);
	}

	@Override
	public void astatine$draw(LivingEntity entity, float yaw, float share) {
		this.render(entity, 0.0, 0.0, 0.0, yaw, share);
	}
}
