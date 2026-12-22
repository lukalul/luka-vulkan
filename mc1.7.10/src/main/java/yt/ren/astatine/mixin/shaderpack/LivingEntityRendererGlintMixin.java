package yt.ren.astatine.mixin.shaderpack;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.minecraft.client.render.entity.EnderDragonRenderer;
import net.minecraft.client.render.entity.EndermanRenderer;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.SpiderRenderer;
import net.minecraft.entity.living.LivingEntity;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yt.ren.astatine.shaderpack.Shaderpacks;

/**
 * luka: armour glint with gbuffers_armor_glint (1.8.9 {@code ArmorLayerGlintMixin}). 1.7.10 has no armour layer; the
 * glint is inline in LivingEntityRenderer.render, a second pass of the armour model per enchanted piece (glint texture,
 * depth EQUAL, blend SRC_COLOR ONE). Begun where the glint texture is bound, ended at the block's closing
 * glDepthFunc(GL_LEQUAL), before the next piece, and again when the entity ends.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererGlintMixin {
	private static final String RENDER = "render(Lnet/minecraft/entity/living/LivingEntity;DDDFF)V";

	@Inject(
		method = RENDER,
		at = @At(value = "FIELD", opcode = Opcodes.GETSTATIC,
			target = "Lnet/minecraft/client/render/entity/LivingEntityRenderer;ENCHANTMENT_GLINT_LOCATION:Lnet/minecraft/client/resource/Identifier;")
	)
	private void astatine$beginGlint(CallbackInfo callback) {
		Shaderpacks.beginGlint();
	}

	@WrapOperation(method = RENDER, at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glDepthFunc(I)V"))
	private void astatine$endGlint(int func, Operation<Void> original) {
		original.call(func);

		if (func == 515) { // GL_LEQUAL: the end of the glint block (or of the hurt overlay, harmless)
			Shaderpacks.endSpecial(ProgramId.ArmorGlint);
		}
	}

	@Inject(
		method = RENDER,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/entity/LivingEntityRenderer;bindTexture(Lnet/minecraft/entity/living/LivingEntity;IF)I")
	)
	private void astatine$endBeforePiece(CallbackInfo callback) {
		Shaderpacks.endSpecial(ProgramId.ArmorGlint);
	}

	/**
	 * luka: no glint and no glowing eyes in the shadow map (Shaderpacks.skipInShadow). An armour pass answers 15 in its low
	 * bits for an enchanted piece and 1 for a plain one; the eyes of these mobs are such a pass of their own.
	 */
	@WrapOperation(
		method = RENDER,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/entity/LivingEntityRenderer;bindTexture(Lnet/minecraft/entity/living/LivingEntity;IF)I")
	)
	private int astatine$shadowPass(LivingEntityRenderer renderer, LivingEntity entity, int pass, float tickDelta, Operation<Integer> original) {
		if (!Shaderpacks.skipInShadow()) return original.call(renderer, entity, pass, tickDelta);
		if (renderer instanceof SpiderRenderer || renderer instanceof EndermanRenderer || renderer instanceof EnderDragonRenderer) return -1;
		int result = original.call(renderer, entity, pass, tickDelta);
		return result > 0 && (result & 15) == 15 ? result & ~15 | 1 : result;
	}

	@Inject(method = RENDER, at = @At("RETURN"))
	private void astatine$endEntity(CallbackInfo callback) {
		Shaderpacks.endSpecial(ProgramId.ArmorGlint);
	}
}
