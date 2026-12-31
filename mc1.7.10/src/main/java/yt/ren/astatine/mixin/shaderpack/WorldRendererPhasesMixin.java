package yt.ren.astatine.mixin.shaderpack;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.minecraft.client.render.Culler;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.world.HitResult;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.Native;
import yt.ren.astatine.compat.RigFlags;
import yt.ren.astatine.render.EntityGroups;
import yt.ren.astatine.render.geometry.Poses;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * 1.8.9 WorldRendererMixin's shader pack phases on 1.7.10's WorldRenderer: entities, block entities (drawn at the end
 * of renderEntities here), sky, block outline, mining progress, and the pack's fast / fancy cloud choice. 1.7.10 has
 * no world border.
 */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererPhasesMixin {
	@Inject(method = "renderEntities", at = @At("HEAD"), cancellable = true)
	private void astatine$beginEntities(LivingEntity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.skipAllRendering()) {
			callback.cancel();
			return;
		}
		Shaderpacks.phase(WorldRenderingPhase.ENTITIES);
		if (EntityGroups.on) {
			Native.beginCapture();
		}
		Poses.begin(EntityGroups.on && RigFlags.POSES && !Shaderpacks.isWorldActive());
	}

	@Inject(method = "renderEntities", at = @At("RETURN"))
	private void astatine$endEntities(LivingEntity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		Poses.end();
		Native.endCapture();
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(
		method = "renderEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/platform/Lighting;turnOn()V", ordinal = 0, shift = At.Shift.AFTER)
	)
	private void astatine$beginBlockEntities(LivingEntity camera, Culler culler, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.BLOCK_ENTITIES);
	}

	@Inject(method = "renderSky", at = @At("HEAD"))
	private void astatine$beginSky(float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.SKY);
	}

	@Inject(method = "renderSky", at = @At("RETURN"))
	private void astatine$endSky(float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderBlockOutline", at = @At("HEAD"))
	private void astatine$beginOutline(PlayerEntity camera, HitResult hit, int mode, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.OUTLINE);
	}

	@Inject(method = "renderBlockOutline", at = @At("RETURN"))
	private void astatine$endOutline(PlayerEntity camera, HitResult hit, int mode, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderMiningProgress", at = @At("HEAD"))
	private void astatine$beginDestroy(Tesselator tesselator, PlayerEntity camera, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.DESTROY);
	}

	@Inject(method = "renderMiningProgress", at = @At("RETURN"))
	private void astatine$endDestroy(Tesselator tesselator, PlayerEntity camera, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	/** The pack's cloud setting: FAST and FANCY override the graphics setting that picks 1.7.10's cloud style. */
	@ModifyExpressionValue(method = "renderClouds", at = @At(value = "FIELD", target = "Lnet/minecraft/client/options/GameOptions;fancyGraphics:Z", opcode = Opcodes.GETFIELD))
	private boolean astatine$cloudStyle(boolean fancy) {
		if (Shaderpacks.isActive()) {
			int mode = Shaderpacks.cloudRenderMode(-1);
			if (mode == 1) {
				return false;
			}
			if (mode == 2) {
				return true;
			}
		}
		return fancy;
	}
}
