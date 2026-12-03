package yt.ren.astatine.mixin.shaderpack;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleManager;
import net.minecraft.client.entity.particle.Particle;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.ItemInHandRenderer;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.world.WorldRenderer;
import net.minecraft.entity.Entity;
import org.lwjgl.opengl.GL11;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.compat.GLCompat;
import yt.ren.astatine.render.RenderScale;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * The shader pack frame on 1.7.10's GameRenderer: 1.8.9's GameRendererMixin shader hooks (world begin and end, frame
 * begin, camera capture, weather, cloud and particle phases) and GameRendererPassesMixin (particles and weather after
 * the translucent terrain, the solid hand before it, depth range, hand depth, sky and weather switches).
 *
 * 1.7.10's renderWorld(float, long) is 1.8.9's render(int, float, long) with the anaglyph loop inside it. The
 * translucent terrain is one of three render(camera, 1, tickDelta) calls (fancy anaglyph, fancy, fast), only one of
 * which runs in a frame. There is no world border. Call sites use MixinExtras wrappers, not redirects, so they chain with
 * other mods' wrappers (luka's cbui wraps calls in these methods too).
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererPassesMixin {
	@Shadow
	private Minecraft minecraft;

	@Shadow
	float fogRed;

	@Shadow
	float fogGreen;

	@Shadow
	float fogBlue;

	@Shadow
	private float renderDistance;

	@Shadow
	private double zoom;

	@Shadow
	public static int anaglyphFilter;

	@Unique
	private Entity astatine$particleCamera;

	@Unique
	private float astatine$weatherTickDelta = -1.0f;

	@Unique
	private boolean astatine$solidHand;

	@Shadow
	private void renderItemInHand(float tickDelta, int anaglyphRenderPass) {
		throw new AssertionError();
	}

	@Shadow
	protected abstract void renderSnowAndRain(float tickDelta);

	@Shadow
	public abstract void enableLightMap(double tickDelta);

	@Shadow
	public abstract void disableLightMap(double tickDelta);

	// ---- frame and world (1.8.9 GameRendererMixin) ----

	@Inject(method = "render(F)V", at = @At("HEAD"))
	private void astatine$beginShaderpackFrame(float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.isInitialized()) {
			Shaderpacks.beginFrame();
		}
	}

	@Inject(method = "renderWorld", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glClear(I)V", ordinal = 0, shift = At.Shift.AFTER))
	private void astatine$beginShaderpackWorld(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		if (Shaderpacks.isActive() && this.minecraft.getRenderTarget() != null) {
			long framebuffer = GLCompat.framebufferHandle(this.minecraft.getRenderTarget().frameBufferId);
			Shaderpacks.beginWorld(framebuffer, this.fogRed, this.fogGreen, this.fogBlue);
		}
	}

	@Inject(
		method = "renderWorld",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/Camera;setup(Lnet/minecraft/entity/living/player/PlayerEntity;Z)V", shift = At.Shift.AFTER)
	)
	private void astatine$captureShaderpackCamera(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		if (Shaderpacks.isWorldActive()) {
			int ticks = ((WorldRendererAccessor) this.minecraft.worldRenderer).astatine$ticks();
			Shaderpacks.captureCamera(tickDelta, (ticks + tickDelta) * 0.03F);
		}
	}

	// luka: render scale (render/RenderScale): the world pass draws the main framebuffer at a scaled size
	@Inject(method = "renderWorld", at = @At("HEAD"))
	private void astatine$beginRenderScale(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		RenderScale.begin(this.minecraft.getRenderTarget());
	}

	@Inject(method = "renderWorld", at = @At("RETURN"))
	private void astatine$endRenderScale(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		RenderScale.end();
	}

	@Inject(method = "renderWorld", at = @At("RETURN"))
	private void astatine$endShaderpackWorld(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		boolean world = Shaderpacks.isWorldActive();
		Shaderpacks.endWorld();

		if (world) {
			yt.ren.astatine.shaderpack.NameTags.drawRecorded(tickDelta);
		}
	}

	@Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true)
	private void astatine$beginWeather(float tickDelta, CallbackInfo callback) {
		if (Shaderpacks.isActive() && !Shaderpacks.shouldRenderWeather()) {
			callback.cancel();
			return;
		}
		Shaderpacks.phase(WorldRenderingPhase.RAIN_SNOW);
	}

	@Inject(method = "renderSnowAndRain", at = @At("RETURN"))
	private void astatine$endWeather(float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@Inject(method = "renderClouds", at = @At("HEAD"))
	private void astatine$beginClouds(WorldRenderer worldRenderer, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.CLOUDS);
	}

	@Inject(method = "renderClouds", at = @At("RETURN"))
	private void astatine$endClouds(WorldRenderer worldRenderer, float tickDelta, CallbackInfo callback) {
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	// ---- passes (1.8.9 GameRendererPassesMixin) ----

	@WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/ParticleManager;renderLit(Lnet/minecraft/entity/Entity;F)V"))
	private void astatine$renderLitParticles(ParticleManager particles, Entity camera, float tickDelta, Operation<Void> original) {
		if (Shaderpacks.isActive() && Shaderpacks.particlesAfterTranslucent()) {
			this.astatine$particleCamera = camera;
			return;
		}
		Shaderpacks.phase(WorldRenderingPhase.PARTICLES);
		original.call(particles, camera, tickDelta);
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/ParticleManager;render(Lnet/minecraft/entity/Entity;F)V"))
	private void astatine$renderParticles(ParticleManager particles, Entity camera, float tickDelta, Operation<Void> original) {
		if (Shaderpacks.isActive() && Shaderpacks.particlesAfterTranslucent()) {
			this.astatine$particleCamera = camera;
			return;
		}
		Shaderpacks.phase(WorldRenderingPhase.PARTICLES);
		original.call(particles, camera, tickDelta);
		Shaderpacks.phase(WorldRenderingPhase.NONE);
	}

	@WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderSnowAndRain(F)V"))
	private void astatine$renderWeather(GameRenderer renderer, float tickDelta, Operation<Void> original) {
		if (Shaderpacks.isActive()) {
			this.astatine$weatherTickDelta = tickDelta;
			return;
		}
		original.call(renderer, tickDelta);
	}

	@Inject(
		method = "renderWorld",
		at = {
			@At(value = "INVOKE", target = "Lnet/minecraft/client/render/world/WorldRenderer;render(Lnet/minecraft/entity/living/LivingEntity;ID)I", ordinal = 1, shift = At.Shift.AFTER),
			@At(value = "INVOKE", target = "Lnet/minecraft/client/render/world/WorldRenderer;render(Lnet/minecraft/entity/living/LivingEntity;ID)I", ordinal = 2, shift = At.Shift.AFTER),
			@At(value = "INVOKE", target = "Lnet/minecraft/client/render/world/WorldRenderer;render(Lnet/minecraft/entity/living/LivingEntity;ID)I", ordinal = 3, shift = At.Shift.AFTER)
		}
	)
	private void astatine$renderAfterTranslucent(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		Entity camera = this.astatine$particleCamera;
		this.astatine$particleCamera = null;
		if (camera != null) {
			Shaderpacks.phase(WorldRenderingPhase.PARTICLES);
			this.enableLightMap(tickDelta);
			this.minecraft.particleManager.renderLit(camera, tickDelta);
			Lighting.turnOff();
			this.minecraft.particleManager.render(camera, tickDelta);
			this.disableLightMap(tickDelta);
			Shaderpacks.phase(WorldRenderingPhase.NONE);
		}
		float weatherTickDelta = this.astatine$weatherTickDelta;
		this.astatine$weatherTickDelta = -1.0f;
		if (weatherTickDelta >= 0.0f) {
			GL11.glDepthMask(Shaderpacks.shouldWriteRainAndSnowToDepthBuffer());
			this.renderSnowAndRain(weatherTickDelta);
			GL11.glDepthMask(false);
		}
	}

	@WrapOperation(method = "renderWorld", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glClear(I)V", ordinal = 1))
	private void astatine$clearBeforeHand(int mask, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive()) {
			original.call(mask);
		}
	}

	/**
	 * 1.8.9 drew the solid hand at the world border: after the weather and its glDepthMask(true), before vanilla sets up
	 * the translucent terrain (blend, fog, glDepthMask(false), block atlas bound). Here that is right after the
	 * glDepthMask(true) that follows renderSnowAndRain (ordinal 1 in renderWorld).
	 *
	 * <p>luka: it was at the "water" profiler section, which comes after that setup, so the hand left the item atlas
	 * bound (and depth writes on) for the translucent terrain: water drew with item textures (plain packs) or white
	 * (Complementary).
	 */
	@Inject(
		method = "renderWorld",
		at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glDepthMask(Z)V", ordinal = 1, shift = At.Shift.AFTER)
	)
	private void astatine$renderSolidHand(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		if (!Shaderpacks.isWorldActive() || this.zoom != 1.0) {
			return;
		}
		int anaglyphPass = this.minecraft.options.anaglyph ? anaglyphFilter : 0;
		Shaderpacks.beginHand();
		Shaderpacks.renderSolidHand(tickDelta, () -> {
			GL11.glDepthMask(true);
			this.astatine$solidHand = true;
			this.renderItemInHand(tickDelta, anaglyphPass);
			this.astatine$solidHand = false;
		});
	}

	@ModifyArg(method = "setupCamera", at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/glu/Project;gluPerspective(FFFF)V"), index = 3)
	private float astatine$worldDepthFar(float far) {
		return Shaderpacks.isActive() ? this.renderDistance * 4.0f : far;
	}

	@Inject(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/glu/Project;gluPerspective(FFFF)V"))
	private void astatine$scaleHandDepth(float tickDelta, int anaglyphRenderPass, CallbackInfo callback) {
		if (Shaderpacks.isWorldActive()) {
			GL11.glScalef(1.0f, 1.0f, Shaderpacks.HAND_DEPTH);
		}
	}

	@WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/ItemInHandRenderer;renderHand(F)V"))
	private void astatine$renderHeldItem(ItemInHandRenderer renderer, float tickDelta, Operation<Void> original) {
		if (!Shaderpacks.isWorldActive()) {
			original.call(renderer, tickDelta);
			return;
		}
		boolean translucent = Shaderpacks.isHoldingTranslucent();
		if (this.astatine$solidHand) {
			if (!translucent) {
				original.call(renderer, tickDelta);
			}
			return;
		}
		if (translucent) {
			Shaderpacks.renderTranslucentHand(tickDelta, () -> original.call(renderer, tickDelta));
		}
	}

	@WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/ItemInHandRenderer;renderScreenEffects(F)V"))
	private void astatine$renderScreenEffects(ItemInHandRenderer renderer, float tickDelta, Operation<Void> original) {
		if (!this.astatine$solidHand) {
			original.call(renderer, tickDelta);
		}
	}

	@Inject(method = "renderWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/world/WorldRenderer;renderSky(F)V"))
	private void astatine$renderHorizon(float tickDelta, long renderTimeLimit, CallbackInfo callback) {
		Shaderpacks.renderHorizon();
	}

	@ModifyExpressionValue(method = "renderWorld", at = @At(value = "FIELD", target = "Lnet/minecraft/client/options/GameOptions;viewDistance:I", opcode = Opcodes.GETFIELD))
	private int astatine$alwaysRenderSky(int viewDistance) {
		return Shaderpacks.isWorldActive() ? Math.max(viewDistance, 4) : viewDistance;
	}

	@WrapOperation(method = "tickRain", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/ParticleManager;add(Lnet/minecraft/client/entity/particle/Particle;)V"))
	private void astatine$addRainParticle(ParticleManager particles, Particle particle, Operation<Void> original) {
		if (!Shaderpacks.isActive() || Shaderpacks.shouldRenderWeatherParticles()) {
			original.call(particles, particle);
		}
	}
}
