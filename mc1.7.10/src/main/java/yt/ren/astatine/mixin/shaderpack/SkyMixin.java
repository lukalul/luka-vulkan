package yt.ren.astatine.mixin.shaderpack;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.client.render.world.WorldRenderer;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.Shaderpacks;
import yt.ren.astatine.terrain.async.CaptureSink;

/**
 * Sky phases and the pack's sun, moon, star and sky disc switches on 1.7.10's renderSky. 1.8.9 drew its sky parts from
 * vertex buffers and had a separate renderEndSky; 1.7.10 draws the End sky inline (the first Tesselator.end()), then
 * the light sky, stars and dark sky from display lists (glCallList 0, 1, 2; 3 is the dark plane below the horizon, which
 * 1.8.9 skipped with a pack too) and the sunset, sun, moon and void sides with the Tesselator (end() 1 to 4).
 *
 * luka's cbui wraps some of the same calls (WrapOperation / WrapWithCondition), so these are wrappers too, not
 * redirects: they chain instead of failing. Without a world pass of a pack every wrapper just calls the original.
 */
@Mixin(WorldRenderer.class)
public abstract class SkyMixin {
	@Unique
	private static int astatine$draw(Tesselator tesselator, Operation<Integer> original, WorldRenderingPhase phase, boolean enabled) {
		if (!enabled) {
			((CaptureSink.Holder) (Object) tesselator).astatine$discard();
			return 0;
		}
		Shaderpacks.phase(phase);
		int bytes = original.call(tesselator);
		Shaderpacks.phase(WorldRenderingPhase.SKY);
		return bytes;
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()I", ordinal = 0))
	private int astatine$drawEndSky(Tesselator tesselator, Operation<Integer> original) {
		if (!Shaderpacks.isWorldActive()) {
			return original.call(tesselator);
		}
		return astatine$draw(tesselator, original, WorldRenderingPhase.CUSTOM_SKY, true);
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()I", ordinal = 1))
	private int astatine$drawSunset(Tesselator tesselator, Operation<Integer> original) {
		if (!Shaderpacks.isWorldActive()) {
			return original.call(tesselator);
		}
		return astatine$draw(tesselator, original, WorldRenderingPhase.SUNSET, true);
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()I", ordinal = 2))
	private int astatine$drawSun(Tesselator tesselator, Operation<Integer> original) {
		if (!Shaderpacks.isWorldActive()) {
			return original.call(tesselator);
		}
		return astatine$draw(tesselator, original, WorldRenderingPhase.SUN, Shaderpacks.shouldRenderSun());
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()I", ordinal = 3))
	private int astatine$drawMoon(Tesselator tesselator, Operation<Integer> original) {
		if (!Shaderpacks.isWorldActive()) {
			return original.call(tesselator);
		}
		return astatine$draw(tesselator, original, WorldRenderingPhase.MOON, Shaderpacks.shouldRenderMoon());
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/vertex/Tesselator;end()I", ordinal = 4))
	private int astatine$drawVoid(Tesselator tesselator, Operation<Integer> original) {
		if (!Shaderpacks.isWorldActive()) {
			return original.call(tesselator);
		}
		// luka: the dark box under the horizon (with the dark sky disc) became a big flat dark-blue plane over the world
		// with a pack, as in OptiFine; packs draw their own sky below the horizon, so it is left out with one
		return astatine$draw(tesselator, original, WorldRenderingPhase.VOID, false);
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V", ordinal = 0))
	private void astatine$drawLightSky(int list, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive() || Shaderpacks.shouldRenderSkyDisc()) {
			original.call(list);
		}
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V", ordinal = 1))
	private void astatine$drawStars(int list, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive()) {
			original.call(list);
			return;
		}
		if (Shaderpacks.shouldRenderStars()) {
			Shaderpacks.phase(WorldRenderingPhase.STARS);
			original.call(list);
			Shaderpacks.phase(WorldRenderingPhase.SKY);
		}
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V", ordinal = 2))
	private void astatine$drawDarkSky(int list, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive()) {
			original.call(list);
			return;
		}
		// luka: the dark sky disc under the horizon, see astatine$drawVoid
	}

	@WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V", ordinal = 3))
	private void astatine$skipHorizonVoidPlane(int list, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive()) {
			original.call(list);
		}
	}

	/** 1.7.10's sun and moon rotation: glRotatef(-90, 0, 1, 0) is the ninth rotation in renderSky (the End sky has five). */
	@Inject(method = "renderSky", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glRotatef(FFFF)V", ordinal = 8, shift = At.Shift.AFTER))
	private void astatine$tiltSunPath(float tickDelta, CallbackInfo callback) {
		if (!Shaderpacks.isWorldActive()) {
			return;
		}
		float rotation = Shaderpacks.sunPathRotation();
		if (rotation != 0.0f) {
			GL11.glRotatef(rotation, 0.0f, 0.0f, 1.0f);
		}
	}
}
